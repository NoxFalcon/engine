package com.mewrix.noxfalcon.engine.device

import org.springframework.stereotype.Component
import java.security.KeyFactory
import java.security.interfaces.EdECPublicKey
import java.security.interfaces.XECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64

/**
 * 已注册设备持久化记录（以规范化后的 Ed25519 公钥作为唯一主键）。
 *
 * @property publicKey 规范化后的 Base64URL（无填充）编码 Ed25519 公钥（X.509 SPKI，用于身份标识与验签）
 * @property encPublicKey 规范化后的 Base64URL（无填充）编码 X25519 公钥（X.509 SPKI，用于服务端向设备单向加密）
 * @property name 设备名称
 * @property registeredAt 注册时间（Unix 秒）
 * @property updatedAt 最近更新时间（Unix 秒）
 */
data class RegisteredDevice(
    val publicKey: String,
    val encPublicKey: String,
    val name: String,
    val registeredAt: Long,
    val updatedAt: Long,
)

/**
 * 基于 `data.db` 的设备注册表，提供设备持久化注册与 Curve25519 公钥校验规范化能力。
 */
@Component
class DeviceRegistry(
    private val deviceMapper: DeviceMapper,
) {
    /**
     * 以规范化后的 Ed25519 公钥作为唯一标识原子注册设备，若公钥已存在则返回 `null`。
     *
     * @param normalizedPublicKey 规范化后的 Ed25519 签名公钥
     * @param normalizedEncPublicKey 规范化后的 X25519 加密公钥
     * @param name 设备名称
     * @return 注册成功返回设备记录；若公钥冲突返回 `null`
     */
    fun registerIfAbsent(
        normalizedPublicKey: String,
        normalizedEncPublicKey: String,
        name: String,
    ): RegisteredDevice? {
        val now = Instant.now().epochSecond
        val inserted =
            deviceMapper.insertIfAbsent(
                publicKey = normalizedPublicKey,
                encPublicKey = normalizedEncPublicKey,
                name = name,
                registeredAt = now,
                updatedAt = now,
            )
        if (inserted <= 0) {
            return null
        }
        return RegisteredDevice(
            publicKey = normalizedPublicKey,
            encPublicKey = normalizedEncPublicKey,
            name = name,
            registeredAt = now,
            updatedAt = now,
        )
    }

    /**
     * 按规范化后的 Ed25519 公钥查询已注册设备记录。
     *
     * @param normalizedPublicKey 规范化后的 Ed25519 公钥
     * @return 设备记录，不存在时返回 `null`
     */
    fun findByPublicKey(normalizedPublicKey: String): RegisteredDevice? =
        deviceMapper.findByPublicKey(normalizedPublicKey)

    /**
     * 查询全部已注册设备列表（按注册时间倒序）。
     *
     * @return 已注册设备列表
     */
    fun listAll(): List<RegisteredDevice> = deviceMapper.listAll()

    /**
     * 按规范化后的 Ed25519 公钥更新已注册设备显示名称。
     *
     * @param normalizedPublicKey 规范化后的 Ed25519 公钥
     * @param name 去除首尾空白后的新名称
     * @return 更新后的设备记录，设备不存在时返回 `null`
     */
    fun renameByPublicKey(
        normalizedPublicKey: String,
        name: String,
    ): RegisteredDevice? {
        val now = Instant.now().epochSecond
        if (deviceMapper.updateName(normalizedPublicKey, name, now) == 0) {
            return null
        }
        return deviceMapper.findByPublicKey(normalizedPublicKey)
    }

    /**
     * 按规范化后的 Ed25519 公钥删除已注册设备。
     *
     * @param normalizedPublicKey 规范化后的 Ed25519 公钥
     * @return 删除成功返回 `true`，设备不存在返回 `false`
     */
    fun deleteByPublicKey(normalizedPublicKey: String): Boolean =
        deviceMapper.deleteByPublicKey(normalizedPublicKey) > 0

    /**
     * 校验并规范化 Base64URL（无填充）编码的 Ed25519 公钥（支持 32 字节原始公钥或 X.509 SPKI 格式）。
     *
     * @param rawPublicKey 客户端提交的公钥字符串
     * @return 规范化后的 Base64URL（无填充，X.509 SPKI）公钥，非法时返回 `null`
     */
    fun normalizeEd25519PublicKey(rawPublicKey: String): String? =
        normalizeCurve25519PublicKey(rawPublicKey, ED25519_ALGORITHM, ED25519_SPKI_PREFIX) {
            it is EdECPublicKey
        }

    /**
     * 校验并规范化 Base64URL（无填充）编码的 X25519 公钥（支持 32 字节原始公钥或 X.509 SPKI 格式）。
     *
     * @param rawPublicKey 客户端提交的加密公钥字符串
     * @return 规范化后的 Base64URL（无填充，X.509 SPKI）公钥，非法时返回 `null`
     */
    fun normalizeX25519PublicKey(rawPublicKey: String): String? =
        normalizeCurve25519PublicKey(rawPublicKey, X25519_ALGORITHM, X25519_SPKI_PREFIX) {
            it is XECPublicKey
        }

    /**
     * 统一的 Curve25519 系列公钥校验与规范化辅助方法。
     *
     * @param rawPublicKey 原始 Base64URL（无填充）公钥文本
     * @param algorithm JCA 密钥算法名称（`Ed25519` 或 `X25519`）
     * @param spkiPrefix 12 字节 RFC 8410 SPKI ASN.1 头部
     * @param typeCheck 解析后的公钥类型断言
     * @return 规范化后的 Base64URL（无填充，X.509 SPKI）公钥，非法时返回 `null`
     */
    private fun normalizeCurve25519PublicKey(
        rawPublicKey: String,
        algorithm: String,
        spkiPrefix: ByteArray,
        typeCheck: (Any) -> Boolean,
    ): String? {
        val trimmed = rawPublicKey.trim()
        if (trimmed.isEmpty()) {
            return null
        }

        val decoded = decodeBase64Url(trimmed) ?: return null
        val spkiBytes =
            if (decoded.size == RAW_CURVE25519_KEY_BYTES) {
                spkiPrefix + decoded
            } else {
                decoded
            }

        return try {
            val key = KeyFactory.getInstance(algorithm).generatePublic(X509EncodedKeySpec(spkiBytes))
            if (typeCheck(key)) {
                Base64.getUrlEncoder().withoutPadding().encodeToString(key.encoded)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 按无填充 Base64URL 解码公钥字节。
     *
     * @param value 待解码文本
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
        private const val ED25519_ALGORITHM = "Ed25519"
        private const val X25519_ALGORITHM = "X25519"
        private const val RAW_CURVE25519_KEY_BYTES = 32

        // RFC 8410 Ed25519 SubjectPublicKeyInfo 固定 ASN.1 头部（OID 1.3.101.112）
        private val ED25519_SPKI_PREFIX =
            byteArrayOf(0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x70, 0x03, 0x21, 0x00)

        // RFC 8410 X25519 SubjectPublicKeyInfo 固定 ASN.1 头部（OID 1.3.101.110）
        private val X25519_SPKI_PREFIX =
            byteArrayOf(0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x6E, 0x03, 0x21, 0x00)
    }
}
