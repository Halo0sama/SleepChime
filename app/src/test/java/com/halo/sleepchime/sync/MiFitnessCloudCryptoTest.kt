package com.halo.sleepchime.sync

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * 小米健康云签名/加密原语测试：逐字段对照
 * `docs/research/xiaomi-cloud-test-vectors.json`（合成向量，非敏感）。
 */
class MiFitnessCloudCryptoTest {

    private val ssecurity = Base64.getDecoder().decode("ABEiM0RVZneImaq7zN3u/w==")
    private val nonce = Base64.getDecoder().decode("AQIDBAUGBwgBx9HE")
    private val path = "/app/v1/data/get_fitness_data_by_time"
    private val dataJson = "{\"start_time\":1767225600,\"end_time\":1782086399,\"key\":\"sleep\"}"

    private fun b64(data: ByteArray): String = Base64.getEncoder().encodeToString(data)

    // ---------------------------------------------------------------- nonce / signedNonce

    @Test
    fun `nonce 生成与测试向量一致`() {
        val random8 = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val minuteEpoch = 29_872_580L
        val generated = MiFitnessCloudCrypto.generateNonce(random8, minuteEpoch)
        assertArrayEquals(nonce, generated)
        assertEquals("AQIDBAUGBwgBx9HE", b64(generated))
    }

    @Test
    fun `signedNonce 为 SHA256 ssecurity 加 nonce`() {
        val signed = MiFitnessCloudCrypto.signedNonce(ssecurity, nonce)
        assertEquals("6XgAQtX4J4Ob6Kl3NearZdwqWt8GO+Hkt5MTR2Od4mk=", b64(signed))
    }

    @Test
    fun `minuteEpoch 向下取整到分钟`() {
        assertEquals(0L, MiFitnessCloudCrypto.minuteEpoch(59_999L))
        assertEquals(1L, MiFitnessCloudCrypto.minuteEpoch(60_000L))
        assertEquals(7L, MiFitnessCloudCrypto.minuteEpoch(60_000L * 7 + 59_999L))
    }

    // ---------------------------------------------------------------- 签名 / 加密 form

    @Test
    fun `rc4_hash 与测试向量一致`() {
        val signed = MiFitnessCloudCrypto.signedNonce(ssecurity, nonce)
        val form = linkedMapOf("data" to dataJson)
        val hash = MiFitnessCloudCrypto.signature("POST", path, form, signed)
        assertEquals("dFXMBTwrJJwjTQpIc2yQ35aWGzg=", hash)
    }

    @Test
    fun `加密 form 与测试向量逐字段一致`() {
        val request = MiFitnessCloudCrypto.buildSignedRequest(
            dataJson = dataJson,
            method = "POST",
            path = path,
            ssecurity = ssecurity,
            nonce = nonce,
        )
        assertEquals(dataJson, request.dataJson)
        assertEquals("H0TWjhguv3gfWx8b3QenF6jo5/VAVzhkWAvAY/EGPcJXl3gPOMscjUG9bG0jAwQjn7kpi8ZQzQhOu3MslQ==", request.form["data"])
        assertEquals("ACD9tzsIvFUheAUUq2zmaf3trJZGVGkDM1PCMA==", request.form["rc4_hash__"])
        assertEquals("FVvn7S9tylZXeCKZUdUC/NrMQF4=", request.form["signature"])
        assertEquals("AQIDBAUGBwgBx9HE", request.form["_nonce"])
        assertEquals(setOf("data", "rc4_hash__", "signature", "_nonce"), request.form.keys)
    }

    // ---------------------------------------------------------------- 响应解密

    @Test
    fun `响应 base64 加 RC4 解密 roundtrip`() {
        val plaintext = "{\"code\":0,\"message\":\"ok\",\"result\":{\"data_list\":[]}}"
        val signed = MiFitnessCloudCrypto.signedNonce(ssecurity, nonce)
        val encrypted = b64(MiFitnessCloudCrypto.rc4(signed, plaintext.toByteArray(Charsets.UTF_8)))
        assertEquals(plaintext, MiFitnessCloudCrypto.decryptResponse(encrypted, signed))
    }

    @Test
    fun `解密坏数据返回 null 不崩溃`() {
        val signed = MiFitnessCloudCrypto.signedNonce(ssecurity, nonce)
        assertNull(MiFitnessCloudCrypto.decryptResponse(null, signed))
        assertNull(MiFitnessCloudCrypto.decryptResponse("", signed))
        assertNull(MiFitnessCloudCrypto.decryptResponse("!!!not-base64!!!", signed))
    }

    @Test
    fun `rc4 对称且空 key 抛异常`() {
        val key = "0123456789abcdef".toByteArray(Charsets.UTF_8)
        val data = "hello 眠钟".toByteArray(Charsets.UTF_8)
        val encrypted = MiFitnessCloudCrypto.rc4(key, data)
        assertArrayEquals(data, MiFitnessCloudCrypto.rc4(key, encrypted))
        assertThrows(IllegalArgumentException::class.java) {
            MiFitnessCloudCrypto.rc4(ByteArray(0), data)
        }
    }

    @Test
    fun `RC4 必须丢弃前 1024 字节 keystream 双向断言`() {
        val signed = MiFitnessCloudCrypto.signedNonce(ssecurity, nonce)
        val expectedData = "H0TWjhguv3gfWx8b3QenF6jo5/VAVzhkWAvAY/EGPcJXl3gPOMscjUG9bG0jAwQjn7kpi8ZQzQhOu3MslQ=="
        // 协议变体（discard=1024）与向量一致
        assertEquals(expectedData, b64(MiFitnessCloudCrypto.rc4(signed, dataJson.toByteArray(Charsets.UTF_8))))
        // 标准 RC4（discard=0）必须与向量不一致，防止未来被“优化”成标准 RC4
        val standard = standardRc4(signed, dataJson.toByteArray(Charsets.UTF_8))
        assertFalse(b64(standard) == expectedData)
    }

    /** 标准 RC4（KSA 后不丢弃 keystream），用于反证协议变体。 */
    private fun standardRc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val swap = s[i]; s[i] = s[j]; s[j] = swap
        }
        var i = 0
        j = 0
        fun nextByte(): Int {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val swap = s[i]; s[i] = s[j]; s[j] = swap
            return s[(s[i] + s[j]) and 0xFF]
        }
        return ByteArray(data.size) { index -> (data[index].toInt() xor nextByte()).toByte() }
    }

    @Test
    fun `base64 宽容解码`() {
        assertNull(MiFitnessCloudCrypto.base64DecodeOrNull(null))
        assertNull(MiFitnessCloudCrypto.base64DecodeOrNull("  "))
        assertNull(MiFitnessCloudCrypto.base64DecodeOrNull("not base64 @@@"))
        assertArrayEquals(byteArrayOf(1, 2, 3), MiFitnessCloudCrypto.base64DecodeOrNull("AQID"))
    }
}
