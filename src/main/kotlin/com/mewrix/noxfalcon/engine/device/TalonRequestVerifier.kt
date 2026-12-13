package com.mewrix.noxfalcon.engine.device

import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.HexFormat
import kotlin.math.abs

/**
 * `talon` 设备请求校验器，负责校验请求头时间戳及注册后请求的 Ed25519 签名。
 */
@Component
class TalonRequestVerifier(
    private val deviceRegistry: DeviceRegistry,
) {
    /**
     * 校验请求头中的 Unix 秒级时间戳是否在允许的时间窗口内。
     *
     * @param rawTimestamp `X-Talon-Timestamp` 请求头原始字符串
     * @param now 当前服务端时间（Unix 秒）
     * @return 时间戳格式合法且未超出允许偏移窗口时返回 `true`
     */
    fun verifyTimestamp(
        rawTimestamp: String?,
        now: Long = Instant.now().epochSecond,
    ): Boolean {
        val timestamp = rawTimestamp?.trim()?.toLongOrNull() ?: return false
        return abs(now - timestamp) <= MAX_SKEW_SECONDS
    }

    /**
     * 校验注册后 `talon` 请求的 Ed25519 签名与设备身份。
     *
     * @param rawPublicKey `X-Talon-Public-Key` 请求头中的公钥
     * @param method HTTP 方法（如 `POST`、`GET`）
     * @param path 请求路径（如 `/api/v1/devices/heartbeat`）
     * @param rawTimestamp `X-Talon-Timestamp` 请求头中的 Unix 秒级时间戳
     * @param bodyBytes 原始请求体字节数组
     * @param rawSignature `X-Talon-Signature` 请求头中的 Base64URL（无填充）签名
     * @return 设备已注册且签名验证通过时返回 `true`
     */
    fun verifySignature(
        rawPublicKey: String?,
        method: String,
        path: String,
        rawTimestamp: String?,
        bodyBytes: ByteArray,
        rawSignature: String?,
    ): Boolean {
        if (rawPublicKey.isNullOrBlank() || rawSignature.isNullOrBlank() || rawTimestamp.isNullOrBlank()) {
            return false
        }

        val normalizedKey = deviceRegistry.normalizeEd25519PublicKey(rawPublicKey) ?: return false
        val device = deviceRegistry.findByPublicKey(normalizedKey) ?: return false
        val signatureBytes = decodeBase64Url(rawSignature.trim()) ?: return false
        val payload = buildSigningPayload(method, path, rawTimestamp.trim(), bodyBytes)

        return try {
            val spkiBytes = Base64.getUrlDecoder().decode(device.publicKey)
            val publicKey = KeyFactory.getInstance(KEY_ALGORITHM).generatePublic(X509EncodedKeySpec(spkiBytes))
            val verifier = Signature.getInstance(KEY_ALGORITHM)
            verifier.initVerify(publicKey)
            verifier.update(payload)
            verifier.verify(signatureBytes)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 构造规范化待签名载荷：`<METHOD>\n<PATH>\n<TIMESTAMP>\n<BODY_SHA256_HEX>`。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @param timestamp 时间戳字符串
     * @param bodyBytes 请求体字节数组
     * @return UTF-8 编码的待签名载荷
     */
    fun buildSigningPayload(
        method: String,
        path: String,
        timestamp: String,
        bodyBytes: ByteArray,
    ): ByteArray {
        val bodyHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bodyBytes))
        val canonical = "${method.uppercase()}\n$path\n$timestamp\n$bodyHash"
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * 按无填充 Base64URL 解码签名字节。
     *
     * @param value 编码后的签名文本
     * @return 解码后的字节数组，格式非法或包含 `=` 填充时返回 `null`
     */
    private fun decodeBase64Url(value: String): ByteArray? {
        if (value.contains('=')) {
            return null
        }
        return try {
            Base64.getUrlDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    companion object {
        private const val KEY_ALGORITHM = "Ed25519"
        const val TIMESTAMP_HEADER = "X-Talon-Timestamp"
        const val PUBLIC_KEY_HEADER = "X-Talon-Public-Key"
        const val SIGNATURE_HEADER = "X-Talon-Signature"
        const val MAX_SKEW_SECONDS = 300L
    }
}
