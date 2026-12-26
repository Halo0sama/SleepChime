package com.halo.sleepchime.sync

import java.security.MessageDigest
import java.util.Base64

/**
 * 小米健康云（Mi Fitness 中国区）请求签名 / 加密原语。
 *
 * 协议（已由 Lead 用真实账号验证，见 `docs/research/v021-xiaomi-cloud-protocol.md` §2）：
 * - `nonce = random(8B) + uint32_be(epochSeconds / 60)`
 * - `signedNonce = SHA256(ssecurity + nonce)`
 * - `rc4_hash__ = b64(SHA1("POST&path&data=" + data + "&" + b64(signedNonce)))`
 * - 对 form 每项做 `b64(RC4(signedNonce, value))`
 * - `signature = b64(SHA1("POST&path&data=" + encData + "&rc4_hash__=" + encHash + "&" + b64(signedNonce)))`
 * - `_nonce = b64(nonce)`；响应 = `b64(RC4(signedNonce, plaintextJson))`。
 *
 * 纯 JVM 实现（无 Android 依赖），用 `docs/research/xiaomi-cloud-test-vectors.json`
 * 的合成向量做单测；**不得打印/落盘任何 ssecurity/nonce/cookie**。
 */
object MiFitnessCloudCrypto {

    /** 与 MiCloud/参考实现一致：RC4 先丢弃 1024 字节 keystream。 */
    private const val RC4_DROP_BYTES = 1024

    private const val NONCE_RANDOM_BYTES = 8
    private const val NONCE_TOTAL_BYTES = 12

    private val b64Encoder: Base64.Encoder = Base64.getEncoder()
    private val b64Decoder: Base64.Decoder = Base64.getDecoder()

    // ---------------------------------------------------------------- RC4 / 哈希

    /** RC4 加解密（对称）。key 为空会抛异常（协议要求非空 ssecurity）。 */
    fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        require(key.isNotEmpty()) { "rc4 key must not be empty" }
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val swap = s[i]
            s[i] = s[j]
            s[j] = swap
        }
        var i = 0
        j = 0
        fun nextByte(): Int {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val swap = s[i]
            s[i] = s[j]
            s[j] = swap
            return s[(s[i] + s[j]) and 0xFF]
        }
        repeat(RC4_DROP_BYTES) { nextByte() }
        val out = ByteArray(data.size)
        for (index in data.indices) {
            out[index] = (data[index].toInt() xor nextByte()).toByte()
        }
        return out
    }

    fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun base64Encode(data: ByteArray): String = b64Encoder.encodeToString(data)

    /** 宽容 base64 解码；失败返回 null（不抛异常，调用方按协议错误处理）。 */
    fun base64DecodeOrNull(text: String?): ByteArray? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return runCatching { b64Decoder.decode(raw) }.getOrNull()
    }

    // ---------------------------------------------------------------- nonce / 签名

    /** `nonce = random8 + uint32_be(minuteEpoch)`。 */
    fun generateNonce(random8: ByteArray, minuteEpoch: Long): ByteArray {
        val nonce = ByteArray(NONCE_TOTAL_BYTES)
        for (i in 0 until NONCE_RANDOM_BYTES) {
            nonce[i] = if (i < random8.size) random8[i] else 0
        }
        nonce[8] = ((minuteEpoch shr 24) and 0xFF).toByte()
        nonce[9] = ((minuteEpoch shr 16) and 0xFF).toByte()
        nonce[10] = ((minuteEpoch shr 8) and 0xFF).toByte()
        nonce[11] = (minuteEpoch and 0xFF).toByte()
        return nonce
    }

    /** epoch 毫秒 → 分钟数（nonce 的 4 字节时间戳）。 */
    fun minuteEpoch(clockMillis: Long): Long = Math.floorDiv(clockMillis, 60_000L)

    fun signedNonce(ssecurity: ByteArray, nonce: ByteArray): ByteArray =
        sha256(ssecurity + nonce)

    /**
     * MiCloud 风格签名：`b64(SHA1(method&path&data=...&[rc4_hash__=...&]b64(signedNonce)))`。
     */
    fun signature(
        method: String,
        path: String,
        values: Map<String, String>,
        signedNonce: ByteArray,
    ): String {
        val base = buildString {
            append(method).append('&').append(path).append("&data=").append(values["data"].orEmpty())
            values["rc4_hash__"]?.let { append("&rc4_hash__=").append(it) }
            append('&').append(base64Encode(signedNonce))
        }
        return base64Encode(sha1(base.toByteArray(Charsets.UTF_8)))
    }

    /** 一次请求的签名结果：明文 data、signedNonce（解密响应用）与最终加密 form。 */
    class SignedRequest(
        val dataJson: String,
        val signedNonce: ByteArray,
        /** 最终 POST 的 urlencoded form：data / rc4_hash__ / signature / _nonce。 */
        val form: Map<String, String>,
    )

    /**
     * 构造加密请求 form。
     *
     * @param dataJson 明文 payload（compact JSON，字段顺序会影响签名，调用方需稳定构造）
     */
    fun buildSignedRequest(
        dataJson: String,
        method: String,
        path: String,
        ssecurity: ByteArray,
        nonce: ByteArray,
    ): SignedRequest {
        val signedNonce = signedNonce(ssecurity, nonce)
        val plainForm = linkedMapOf("data" to dataJson)
        plainForm["rc4_hash__"] = signature(method, path, plainForm, signedNonce)

        val encrypted = LinkedHashMap<String, String>(4)
        for ((key, value) in plainForm) {
            encrypted[key] = base64Encode(rc4(signedNonce, value.toByteArray(Charsets.UTF_8)))
        }
        encrypted["signature"] = signature(method, path, encrypted, signedNonce)
        encrypted["_nonce"] = base64Encode(nonce)
        return SignedRequest(dataJson = dataJson, signedNonce = signedNonce, form = encrypted)
    }

    /** 解密响应体：base64 → RC4(signedNonce) → JSON 文本。失败返回 null。 */
    fun decryptResponse(encryptedBody: String?, signedNonce: ByteArray): String? {
        val payload = base64DecodeOrNull(encryptedBody) ?: return null
        return runCatching { String(rc4(signedNonce, payload), Charsets.UTF_8) }.getOrNull()
    }
}
