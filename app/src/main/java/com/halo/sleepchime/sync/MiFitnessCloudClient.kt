package com.halo.sleepchime.sync

import com.halo.sleepchime.core.model.XiaomiCloudSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

/** 云端同步结果（供 [XiaomiHealthGatewayImpl] 映射为缓存/错误文案）。 */
sealed interface MiFitnessCloudSyncResult {
    data class Success(val snapshot: XiaomiCloudSnapshot) : MiFitnessCloudSyncResult

    /** reason 为脱敏中文原因（绝不包含 cookie/token）。 */
    data class Failure(val reason: String, val authExpired: Boolean = false) : MiFitnessCloudSyncResult
}

/** 云端客户端接口（便于 Gateway 单测注入假实现）。 */
interface XiaomiCloudClient {
    suspend fun sync(days: Int = 7): MiFitnessCloudSyncResult
}

/**
 * 小米健康云客户端（Mi Fitness 中国区，协议见 `docs/research/v021-xiaomi-cloud-protocol.md`）。
 *
 * 流程：
 * 1. 从 [XiaomiSession] 的 `accountCookie` 解析 `userId`/`passToken`；
 * 2. `GET serviceLogin?_json=true&sid=miothealth` 换 `ssecurity` + `location`；**passToken 轮换写回会话**；
 * 3. `GET location`（不跟随跳转）收集服务 cookie（cUserId/serviceToken/userId）；
 * 4. 对 sleep/steps/heart_rate 分页发加密 POST，响应 b64+RC4 解密；
 * 5. 401/403 或 auth fail → 重新换票一次后重试；429/5xx 指数退避重试 2 次。
 *
 * 安全：cookie/passToken/ssecurity 只在内存与 App 私有存储中，不打印、不写入任何 summary/缓存；
 * 日志只在 Gateway 层记录脱敏 host/status。
 */
class MiFitnessCloudClient(
    private val sessionProvider: () -> XiaomiSession,
    private val sessionUpdater: (XiaomiSession) -> Unit = {},
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random8: () -> ByteArray = { ByteArray(8).also { DEFAULT_RANDOM.nextBytes(it) } },
    /** 429/5xx/网络抖动重试的基础退避（毫秒）；测试传 0 避免等待。 */
    private val retryDelayMillis: Long = 400L,
    private val loginUrl: String = MiFitnessCloudProtocol.LOGIN_URL,
    private val dataBaseUrl: String = MiFitnessCloudProtocol.DATA_BASE_URL,
    private val zone: ZoneId = ZoneId.of(MiFitnessCloudProtocol.DEFAULT_ZONE_ID),
    /** 仅测试用：允许 http 的 location（生产协议只接受 https）。 */
    private val allowInsecureHttpForTest: Boolean = false,
    /** location host 白名单后缀（默认 xiaomi.com/mi.com/io.mi.com，防 SSRF）。 */
    private val allowedLocationHostSuffixes: List<String> =
        MiFitnessCloudProtocol.ALLOWED_LOCATION_HOST_SUFFIXES,
) : XiaomiCloudClient {

    override suspend fun sync(days: Int): MiFitnessCloudSyncResult {
        val initial = runCatching { sessionProvider() }.getOrNull()
        if (initial == null || !initial.loggedIn || initial.accountCookie.isNullOrBlank()) {
            return MiFitnessCloudSyncResult.Failure(REASON_NOT_LOGGED_IN)
        }

        var login = try {
            performLogin(initial)
        } catch (e: MiFitnessCloudAuthException) {
            return MiFitnessCloudSyncResult.Failure(
                e.message ?: REASON_AUTH_EXPIRED,
                authExpired = true,
            )
        } catch (e: MiFitnessCloudApiException) {
            return MiFitnessCloudSyncResult.Failure(e.message ?: REASON_UNAVAILABLE)
        } catch (e: IOException) {
            return MiFitnessCloudSyncResult.Failure(networkReason(e))
        } catch (e: Exception) {
            return MiFitnessCloudSyncResult.Failure(REASON_UNAVAILABLE)
        }

        val safeDays = days.coerceIn(1, 90)
        val range = MiFitnessCloudProtocol.timeRange(safeDays, clock(), zone)
        var authRetried = false

        while (true) {
            try {
                val sleepItems = fetchAll("sleep", range, login)
                val stepItems = fetchAll("steps", range, login)
                val heartRateItems = fetchAll("heart_rate", range, login)

                val sleep = MiFitnessCloudParser.parseSleepSessions(sleepItems, zone)
                val steps = MiFitnessCloudParser.summarizeSteps(stepItems, zone)
                val heartRate = MiFitnessCloudParser.summarizeHeartRate(heartRateItems)
                val syncedAt = Instant.ofEpochMilli(clock())
                val snapshot = MiFitnessCloudParser.buildSnapshot(
                    syncedAt = syncedAt,
                    days = safeDays,
                    sleepSessions = sleep,
                    steps = steps,
                    heartRate = heartRate,
                    zone = zone,
                )
                return MiFitnessCloudSyncResult.Success(snapshot)
            } catch (e: MiFitnessCloudAuthException) {
                if (authRetried) {
                    return MiFitnessCloudSyncResult.Failure(
                        e.message ?: REASON_AUTH_EXPIRED,
                        authExpired = true,
                    )
                }
                authRetried = true
                // 用当前（可能已被写回轮换 passToken 的）会话再换一次票
                login = try {
                    val current = runCatching { sessionProvider() }.getOrNull() ?: initial
                    performLogin(current)
                } catch (t: Throwable) {
                    return MiFitnessCloudSyncResult.Failure(REASON_AUTH_EXPIRED, authExpired = true)
                }
            } catch (e: MiFitnessCloudApiException) {
                return MiFitnessCloudSyncResult.Failure(e.message ?: REASON_UNAVAILABLE)
            } catch (e: IOException) {
                return MiFitnessCloudSyncResult.Failure(networkReason(e))
            } catch (e: Exception) {
                return MiFitnessCloudSyncResult.Failure(REASON_UNAVAILABLE)
            }
        }
    }

    // ================================================================
    // 登录 / 换票
    // ================================================================

    private suspend fun performLogin(session: XiaomiSession): LoginState {
        val cookie = session.accountCookie.orEmpty()
        val userId = MiFitnessCookie.value(cookie, "userId")
        val passToken = MiFitnessCookie.value(cookie, "passToken")
        if (userId.isNullOrBlank() || passToken.isNullOrBlank() ||
            !MiFitnessCookie.isValidValue(userId) || !MiFitnessCookie.isValidValue(passToken)
        ) {
            throw MiFitnessCloudAuthException(REASON_AUTH_EXPIRED)
        }

        val loginRequest = Request.Builder()
            .url(loginUrl)
            .header("Cookie", "userId=$userId; passToken=$passToken")
            .header("User-Agent", MiFitnessCloudProtocol.USER_AGENT)
            .get()
            .build()
        val responseText: String = try {
            execute(loginRequest).use { response ->
                if (response.code == 401 || response.code == 403) {
                    throw MiFitnessCloudAuthException(REASON_AUTH_EXPIRED)
                }
                if (!response.isSuccessful) {
                    throw MiFitnessCloudApiException("小米账号登录服务返回 HTTP ${response.code}")
                }
                response.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw MiFitnessCloudApiException(networkReason(e))
        }

        val payload = MiFitnessCloudProtocol.parseLoginPayload(responseText)
            ?: throw MiFitnessCloudApiException("小米账号登录响应格式异常")
        if (payload.code != 0) {
            throw MiFitnessCloudAuthException("小米账号登录态已失效（code=${payload.code}），请重新登录")
        }
        val ssecurity = MiFitnessCloudCrypto.base64DecodeOrNull(payload.ssecurityB64)
            ?: throw MiFitnessCloudApiException("登录响应缺少 ssecurity")
        val newUserId = payload.userId?.takeIf { it.isNotBlank() } ?: userId
        val newPassToken = payload.passToken?.takeIf { it.isNotBlank() } ?: passToken

        // passToken 轮换：写回本地会话（保留 cookie 其他字段；不打印任何凭证）
        if (newPassToken != passToken || newUserId != userId) {
            val updatedCookie = MiFitnessCookie.replaceValue(
                MiFitnessCookie.replaceValue(cookie, "passToken", newPassToken),
                "userId",
                newUserId,
            )
            val updated = session.copy(accountCookie = updatedCookie, savedAt = clock())
            runCatching { sessionUpdater(updated) }
        }

        val location = payload.location?.takeIf {
            MiFitnessCloudProtocol.isAllowedLocationUrl(
                url = it,
                allowedHostSuffixes = allowedLocationHostSuffixes,
                allowHttpForTest = allowInsecureHttpForTest,
            )
        } ?: throw MiFitnessCloudApiException("登录响应缺少可信的服务跳转地址")
        val serviceCookies = fetchServiceCookies(location, newUserId, newPassToken)
        if (serviceCookies.isEmpty()) {
            throw MiFitnessCloudApiException("小米健康云服务会话获取失败")
        }
        // 独立复核 checklist #3：serviceToken 缺失即视为登录失败（不能盲打数据接口）
        if (!MiFitnessCookie.isValidValue(serviceCookies["serviceToken"])) {
            throw MiFitnessCloudAuthException("小米健康云服务会话缺少 serviceToken，请重新登录小米账号")
        }
        return LoginState(
            userId = newUserId,
            passToken = newPassToken,
            ssecurity = ssecurity,
            serviceCookie = MiFitnessCookie.join(serviceCookies),
        )
    }

    /** GET location（不跟随跳转），从 Set-Cookie 收集服务会话 cookie。 */
    private suspend fun fetchServiceCookies(
        location: String,
        userId: String,
        passToken: String,
    ): Map<String, String> {
        val request = Request.Builder()
            .url(location)
            .header("Cookie", "userId=$userId; passToken=$passToken")
            .header("User-Agent", MiFitnessCloudProtocol.USER_AGENT)
            .get()
            .build()
        return try {
            execute(request).use { response ->
                if (response.code >= 400) {
                    throw MiFitnessCloudApiException("小米健康云服务会话获取失败（HTTP ${response.code}）")
                }
                val cookies = LinkedHashMap<String, String>()
                for (header in response.headers("Set-Cookie")) {
                    val pair = header.substringBefore(';').trim()
                    if (!pair.contains('=')) continue
                    val name = pair.substringBefore('=').trim()
                    val value = pair.substringAfter('=', "").trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) cookies[name] = value
                }
                cookies
            }
        } catch (e: IOException) {
            throw MiFitnessCloudApiException(networkReason(e))
        }
    }

    // ================================================================
    // 数据请求（分页 + 重试 + 解密）
    // ================================================================

    private suspend fun fetchAll(
        key: String,
        range: LongRange,
        login: LoginState,
    ): List<JSONObject> {
        val items = ArrayList<JSONObject>()
        val seenCursors = HashSet<String>()
        var nextKey: String? = null
        var page = 0
        while (true) {
            if (++page > MiFitnessCloudProtocol.MAX_PAGES) {
                throw MiFitnessCloudApiException("云端分页超过安全上限")
            }
            val payload = JSONObject()
                .put("start_time", range.first)
                .put("end_time", range.last)
                .put("key", key)
            if (!nextKey.isNullOrBlank()) payload.put("next_key", nextKey)

            val result = requestData(login, payload.toString())
            val dataList = result.optJSONArray("data_list")
            if (dataList != null) {
                for (index in 0 until dataList.length()) {
                    dataList.optJSONObject(index)?.let { items.add(it) }
                }
            }
            val hasMore = result.optBoolean("has_more", false)
            val candidate = result.optString("next_key", "").trim()
            if (!hasMore || candidate.isEmpty()) return items
            if (!seenCursors.add(candidate)) {
                throw MiFitnessCloudApiException("云端分页游标异常")
            }
            nextKey = candidate
        }
    }

    private suspend fun requestData(login: LoginState, dataJson: String): JSONObject {
        var transientAttempts = 0
        while (true) {
            val nonce = MiFitnessCloudCrypto.generateNonce(
                random8(),
                MiFitnessCloudCrypto.minuteEpoch(clock()),
            )
            val signed = MiFitnessCloudCrypto.buildSignedRequest(
                dataJson = dataJson,
                method = "POST",
                path = MiFitnessCloudProtocol.DATA_PATH,
                ssecurity = login.ssecurity,
                nonce = nonce,
            )
            val form = FormBody.Builder()
            for ((name, value) in signed.form) form.add(name, value)
            val request = Request.Builder()
                .url(dataBaseUrl.trimEnd('/') + MiFitnessCloudProtocol.DATA_PATH)
                .header("Cookie", login.serviceCookie)
                .header("User-Agent", MiFitnessCloudProtocol.USER_AGENT)
                .post(form.build())
                .build()

            val response = try {
                execute(request)
            } catch (e: IOException) {
                if (transientAttempts < MAX_TRANSIENT_RETRIES) {
                    transientAttempts++
                    delay(backoffMillis(transientAttempts))
                    continue
                }
                throw MiFitnessCloudApiException(networkReason(e))
            }

            try {
                val status = response.code
                if (status == 401 || status == 403) {
                    throw MiFitnessCloudAuthException(REASON_AUTH_EXPIRED)
                }
                if (status == 429 || status >= 500) {
                    if (transientAttempts < MAX_TRANSIENT_RETRIES) {
                        transientAttempts++
                        delay(backoffMillis(transientAttempts))
                        continue
                    }
                    throw MiFitnessCloudApiException("小米健康云暂时不可用（HTTP $status）")
                }
                if (!response.isSuccessful) {
                    throw MiFitnessCloudApiException("小米健康云请求失败（HTTP $status）")
                }
                val bodyText = response.body?.string().orEmpty()
                val plaintext = MiFitnessCloudCrypto.decryptResponse(bodyText, signed.signedNonce)
                    ?: throw MiFitnessCloudApiException("云端响应解密失败")
                val json = runCatching { JSONObject(plaintext) }.getOrNull()
                    ?: throw MiFitnessCloudApiException("云端响应格式异常")
                val code = json.optInt("code", 0)
                val message = json.optString("message", "")
                if (code != 0) {
                    if (MiFitnessCloudProtocol.isAuthErrorCode(code, message)) {
                        throw MiFitnessCloudAuthException(REASON_AUTH_EXPIRED)
                    }
                    throw MiFitnessCloudApiException("云端返回错误（code=$code）")
                }
                return json.optJSONObject("result") ?: JSONObject()
            } finally {
                response.close()
            }
        }
    }

    private fun backoffMillis(attempt: Int): Long =
        min(retryDelayMillis * attempt, 4_000L)

    // ================================================================
    // OkHttp suspend 适配
    // ================================================================

    private suspend fun execute(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isCancelled) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isCancelled) response.close() else continuation.resume(response)
                }
            })
        }

    private class LoginState(
        val userId: String,
        val passToken: String,
        val ssecurity: ByteArray,
        val serviceCookie: String,
    )

    private class MiFitnessCloudAuthException(message: String) : Exception(message)

    private class MiFitnessCloudApiException(message: String) : Exception(message)

    companion object {
        const val REASON_NOT_LOGGED_IN = "未登录小米账号"
        const val REASON_AUTH_EXPIRED = "小米账号登录态已失效，请重新登录"
        const val REASON_UNAVAILABLE = "小米健康云暂时不可用，请稍后重试"

        private const val MAX_TRANSIENT_RETRIES = 2

        private val DEFAULT_RANDOM = SecureRandom()

        /** 连接 15s / 读 30s；不自动跟随跳转（location 需要手工收集 Set-Cookie）。 */
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()

        private fun networkReason(e: IOException): String = when (e) {
            is java.net.SocketTimeoutException -> "云端健康同步超时，请稍后重试"
            is java.net.UnknownHostException -> "网络不可用，无法连接小米健康云"
            else -> "网络异常，云端健康同步失败"
        }
    }
}
