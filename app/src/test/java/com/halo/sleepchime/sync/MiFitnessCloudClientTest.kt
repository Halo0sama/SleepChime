package com.halo.sleepchime.sync

import java.net.URLDecoder
import java.util.Base64
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 小米健康云客户端全链路测试（MockWebServer，**不连真实账号**）：
 * 登录换票 → Set-Cookie → 加密请求（服务端解密校验）→ 加密响应 → RC4 解密 → 解析/分页/重试。
 */
class MiFitnessCloudClientTest {

    private lateinit var server: MockWebServer

    private val ssecurityB64 = "ABEiM0RVZneImaq7zN3u/w=="
    private val ssecurity = Base64.getDecoder().decode(ssecurityB64)
    private val fixedNowMillis = 1_792_354_800_000L // 与测试向量 nonce 时间戳一致
    private val rotatedPassToken = "rotated-pass-token"

    private var session = XiaomiSession(
        loggedIn = true,
        accountCookie = "userId=123456789; passToken=synthetic-pass-token; cUserId=synthetic",
        nickname = "测试用户",
        savedAt = 1L,
    )
    private val updatedSessions = mutableListOf<XiaomiSession>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    // ---------------------------------------------------------------- 测试数据（合成）

    private val sleepItemNight = """
        {"key":"sleep","sid":"synthetic","time":1792354800,"update_time":1792354800,
         "value":"{\"awake_count\":3,\"bedtime\":1792260000,\"device_bedtime\":1792260060,\"device_wake_up_time\":1792287000,\"duration\":450,\"items\":[{\"start_time\":1792260000,\"end_time\":1792265400,\"state\":2}],\"sleep_awake_duration\":25,\"sleep_deep_duration\":100,\"sleep_light_duration\":250,\"timezone\":\"Asia/Shanghai\",\"wake_up_time\":1792287000}",
         "zone_name":"Asia/Shanghai","zone_offset":28800}
    """.trimIndent()

    private val sleepItemNap = """
        {"key":"sleep","sid":"synthetic","time":1792354800,"update_time":1792354800,
         "value":"{\"awake_count\":0,\"bedtime\":1792316400,\"device_bedtime\":1792316400,\"device_wake_up_time\":1792319400,\"duration\":50,\"items\":[{\"start_time\":1792316400,\"end_time\":1792319400,\"state\":2}],\"sleep_awake_duration\":0,\"sleep_deep_duration\":0,\"sleep_light_duration\":50,\"timezone\":\"Asia/Shanghai\",\"wake_up_time\":1792319400}",
         "zone_name":"Asia/Shanghai","zone_offset":28800}
    """.trimIndent()

    private fun sleepResponse(vararg items: String, hasMore: Boolean = false, nextKey: String? = null): String =
        JSONObject()
            .put("code", 0).put("message", "ok")
            .put(
                "result",
                JSONObject()
                    .put("data_list", org.json.JSONArray().apply { items.forEach { put(JSONObject(it)) } })
                    .put("has_more", hasMore)
                    .apply { if (nextKey != null) put("next_key", nextKey) },
            )
            .toString()

    private val stepsResponse = """
        {"code":0,"message":"ok","result":{"data_list":[
          {"key":"steps","sid":"synthetic","time":1792300000,"update_time":1792354800,
           "value":"{\"calories\":120,\"distance\":1800,\"steps\":2600,\"time\":1792300000}","zone_name":"Asia/Shanghai","zone_offset":28800},
          {"key":"steps","sid":"synthetic","time":1792310000,"update_time":1792354800,
           "value":"{\"calories\":90,\"distance\":1200,\"steps\":1800,\"time\":1792310000}","zone_name":"Asia/Shanghai","zone_offset":28800}
        ],"has_more":false}}
    """.trimIndent()

    private val heartRateResponse = """
        {"code":0,"message":"ok","result":{"data_list":[
          {"key":"heart_rate","sid":"synthetic","time":1792350000,"update_time":1792354800,
           "value":"{\"bpm\":58,\"time\":1792350000,\"type\":0}","zone_name":"Asia/Shanghai","zone_offset":28800},
          {"key":"heart_rate","sid":"synthetic","time":1792340000,"update_time":1792354800,
           "value":"{\"bpm\":72,\"time\":1792340000,\"type\":1}","zone_name":"Asia/Shanghai","zone_offset":28800}
        ],"has_more":false}}
    """.trimIndent()

    // ---------------------------------------------------------------- MockWebServer dispatcher

    private inner class CloudDispatcher(
        private val authFailOnce: Boolean = false,
        private val rateLimitOnce: Boolean = false,
        private val paginateSleep: Boolean = false,
        private val loginInvalid: Boolean = false,
        private val noServiceToken: Boolean = false,
        private val locationOutsideWhitelist: Boolean = false,
        private val redirectStatus: Int = 200,
        private val clientErrorForFirstData: Boolean = false,
    ) : Dispatcher() {

        var loginCount = 0
            private set
        var dataCallCount = 0
            private set
        val requestForms = mutableListOf<Map<String, String>>()
        val decryptedPayloads = mutableListOf<JSONObject>()
        private var authFailed = false
        private var rateLimited = false
        private var clientErrorSent = false
        private var sleepPage = 0

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            return when {
                path.startsWith("/pass/serviceLogin") -> loginResponse()
                path.startsWith("/sts") -> serviceRedirect()
                path == MiFitnessCloudProtocol.DATA_PATH -> dataResponse(request)
                else -> MockResponse().setResponseCode(404)
            }
        }

        private fun loginResponse(): MockResponse {
            loginCount++
            if (loginInvalid) {
                return MockResponse().setResponseCode(200).setBody("unexpected-body")
            }
            val location = if (locationOutsideWhitelist) {
                "https://evil.example.com/sts?ticket=synthetic"
            } else {
                server.url("/sts?ticket=synthetic").toString()
            }
            val body = "&&&START&&&" + JSONObject()
                .put("code", 0)
                .put("userId", 123456789L)
                .put("passToken", rotatedPassToken)
                .put("ssecurity", ssecurityB64)
                .put("location", location)
                .toString()
            return MockResponse().setResponseCode(200).setBody(body)
        }

        private fun serviceRedirect(): MockResponse {
            if (redirectStatus >= 400) return MockResponse().setResponseCode(redirectStatus)
            val response = MockResponse().setResponseCode(200)
            if (!noServiceToken) {
                response.addHeader("Set-Cookie", "serviceToken=synthetic-service-token; Path=/; HttpOnly")
            }
            response.addHeader("Set-Cookie", "cUserId=synthetic; Path=/")
            response.addHeader("Set-Cookie", "userId=123456789; Path=/")
            return response
        }

        private fun dataResponse(request: RecordedRequest): MockResponse {
            dataCallCount++
            val form = parseForm(request.body.readUtf8())
            requestForms.add(form)
            val nonce = Base64.getDecoder().decode(form.getValue("_nonce"))
            val signed = MiFitnessCloudCrypto.signedNonce(ssecurity, nonce)
            val dataJson = MiFitnessCloudCrypto.decryptResponse(form.getValue("data"), signed)
                ?: return MockResponse().setResponseCode(500)
            val payload = JSONObject(dataJson)
            decryptedPayloads.add(payload)

            if (clientErrorForFirstData && !clientErrorSent) {
                clientErrorSent = true
                return MockResponse().setResponseCode(400)
            }
            if (authFailOnce && !authFailed) {
                authFailed = true
                return MockResponse().setResponseCode(401)
            }
            if (rateLimitOnce && !rateLimited) {
                rateLimited = true
                return MockResponse().setResponseCode(429)
            }

            val key = payload.optString("key", "")
            val plaintext = when (key) {
                "sleep" -> when {
                    !paginateSleep -> sleepResponse(sleepItemNight, sleepItemNap)
                    else -> {
                        sleepPage++
                        if (sleepPage == 1) {
                            sleepResponse(sleepItemNight, hasMore = true, nextKey = "cursor-2")
                        } else {
                            sleepResponse(sleepItemNap)
                        }
                    }
                }

                "steps" -> stepsResponse
                else -> heartRateResponse
            }
            return MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/plain")
                .setBody(encrypt(plaintext, signed))
        }

        private fun encrypt(plaintext: String, signed: ByteArray): String =
            MiFitnessCloudCrypto.base64Encode(
                MiFitnessCloudCrypto.rc4(signed, plaintext.toByteArray(Charsets.UTF_8)),
            )
    }

    private fun parseForm(body: String): Map<String, String> =
        body.split('&')
            .filter { it.contains('=') }
            .associate { pair ->
                val key = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                key to value
            }

    private fun newClient(): MiFitnessCloudClient = MiFitnessCloudClient(
        sessionProvider = { session },
        sessionUpdater = {
            updatedSessions.add(it)
            session = it
        },
        httpClient = MiFitnessCloudClient.defaultHttpClient(),
        clock = { fixedNowMillis },
        random8 = { byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8) },
        retryDelayMillis = 0L,
        loginUrl = server.url("/pass/serviceLogin?_json=true&sid=miothealth").toString(),
        dataBaseUrl = server.url("/").toString(),
        allowInsecureHttpForTest = true,
        allowedLocationHostSuffixes = listOf("localhost", "127.0.0.1"),
    )

    private fun successOf(result: MiFitnessCloudSyncResult): MiFitnessCloudSyncResult.Success {
        assertTrue("expected success but was $result", result is MiFitnessCloudSyncResult.Success)
        return result as MiFitnessCloudSyncResult.Success
    }

    private fun failureOf(result: MiFitnessCloudSyncResult): MiFitnessCloudSyncResult.Failure {
        assertTrue("expected failure but was $result", result is MiFitnessCloudSyncResult.Failure)
        return result as MiFitnessCloudSyncResult.Failure
    }

    // ---------------------------------------------------------------- 全链路

    @Test
    fun `完整链路：登录换票 收集服务cookie 加密请求 解密响应`() = runSyncTest {
        val dispatcher = CloudDispatcher()
        server.dispatcher = dispatcher
        val result = successOf(newClient().sync(7))

        assertEquals(1, dispatcher.loginCount)
        assertEquals(3, dispatcher.dataCallCount) // sleep + steps + heart_rate
        assertEquals(setOf("sleep", "steps", "heart_rate"), dispatcher.decryptedPayloads.map { it.getString("key") }.toSet())
        // 请求 form 必须包含协议要求的 4 个字段
        assertTrue(dispatcher.requestForms.all { it.keys == setOf("data", "rc4_hash__", "signature", "_nonce") })
        // 加密请求里的 payload 含正确时间窗与 key
        val sleepPayload = dispatcher.decryptedPayloads.first { it.getString("key") == "sleep" }
        assertTrue(sleepPayload.getLong("start_time") > 0L)
        assertTrue(sleepPayload.getLong("end_time") >= sleepPayload.getLong("start_time"))

        val snapshot = result.snapshot
        assertEquals(2, snapshot.sleepSessions.size)
        assertEquals(1, snapshot.sleepNights)
        assertEquals(4400L, snapshot.stepsTotal)
        assertEquals(65, snapshot.avgHeartRateBpm)
        assertEquals(58, snapshot.latestHeartRateBpm)

        // passToken 轮换写回会话（保留 userId）
        assertTrue(updatedSessions.isNotEmpty())
        val cookie = updatedSessions.last().accountCookie.orEmpty()
        assertTrue(cookie.contains("passToken=$rotatedPassToken"))
        assertTrue(cookie.contains("userId=123456789"))
        assertFalse(cookie.contains("synthetic-pass-token"))
    }

    @Test
    fun `401 后重新换票一次并重试成功`() = runSyncTest {
        val dispatcher = CloudDispatcher(authFailOnce = true)
        server.dispatcher = dispatcher
        successOf(newClient().sync(7))
        assertEquals(2, dispatcher.loginCount) // 初次 + 重登一次
    }

    @Test
    fun `429 指数退避重试后成功`() = runSyncTest {
        val dispatcher = CloudDispatcher(rateLimitOnce = true)
        server.dispatcher = dispatcher
        successOf(newClient().sync(7))
        assertEquals(1, dispatcher.loginCount) // 不需要重登
        assertEquals(4, dispatcher.dataCallCount) // 首次 429 + sleep + steps + hr
    }

    @Test
    fun `分页 has_more next_key 拉取第二页并合并`() = runSyncTest {
        val dispatcher = CloudDispatcher(paginateSleep = true)
        server.dispatcher = dispatcher
        val result = successOf(newClient().sync(7))

        assertEquals(4, dispatcher.dataCallCount) // sleep 两页 + steps + hr
        assertEquals(2, result.snapshot.sleepSessions.size)
        val sleepPayloads = dispatcher.decryptedPayloads.filter { it.getString("key") == "sleep" }
        assertEquals(2, sleepPayloads.size)
        assertFalse(sleepPayloads[0].has("next_key"))
        assertEquals("cursor-2", sleepPayloads[1].getString("next_key"))
    }

    // ---------------------------------------------------------------- 失败 / 加固

    @Test
    fun `未登录不发请求直接失败`() = runSyncTest {
        session = XiaomiSession.EMPTY
        val failure = failureOf(newClient().sync(7))
        assertEquals(MiFitnessCloudClient.REASON_NOT_LOGGED_IN, failure.reason)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `登录响应格式异常返回失败`() = runSyncTest {
        server.dispatcher = CloudDispatcher(loginInvalid = true)
        val failure = failureOf(newClient().sync(7))
        assertTrue(failure.reason.contains("登录响应格式异常"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `serviceToken 缺失视为登录失败`() = runSyncTest {
        server.dispatcher = CloudDispatcher(noServiceToken = true)
        val failure = failureOf(newClient().sync(7))
        assertTrue(failure.reason.contains("serviceToken"))
        // 不会盲打数据接口
        assertEquals(2, server.requestCount) // login + redirect
    }

    @Test
    fun `location host 不在白名单时拒绝请求防 SSRF`() = runSyncTest {
        server.dispatcher = CloudDispatcher(locationOutsideWhitelist = true)
        val failure = failureOf(newClient().sync(7))
        assertTrue(failure.reason.contains("跳转地址"))
        assertEquals(1, server.requestCount) // 只有登录请求，没有去请求 evil host
    }

    @Test
    fun `4xx 不重试`() = runSyncTest {
        val dispatcher = CloudDispatcher(clientErrorForFirstData = true)
        server.dispatcher = dispatcher
        val failure = failureOf(newClient().sync(7))
        assertTrue(failure.reason.contains("HTTP 400"))
        assertEquals(1, dispatcher.dataCallCount)
    }

    @Test
    fun `redirect 失败时仍写回轮换的 passToken`() = runSyncTest {
        server.dispatcher = CloudDispatcher(redirectStatus = 500)
        val failure = failureOf(newClient().sync(7))
        assertTrue(failure.reason.contains("服务会话获取失败"))
        assertTrue(updatedSessions.isNotEmpty())
        assertTrue(updatedSessions.last().accountCookie.orEmpty().contains("passToken=$rotatedPassToken"))
    }

    private fun runSyncTest(block: suspend () -> Unit) =
        kotlinx.coroutines.runBlocking { block() }
}
