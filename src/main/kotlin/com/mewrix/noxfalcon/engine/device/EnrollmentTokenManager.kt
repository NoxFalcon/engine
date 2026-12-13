package com.mewrix.noxfalcon.engine.device

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.HexFormat

/**
 * 签发给 Console 的一次性设备注册码结果。
 *
 * @property token 原始一次性注册码（仅签发时返回一次）
 * @property expiresAt 过期时间（Unix 秒）
 */
data class IssuedEnrollmentToken(
    val token: String,
    val expiresAt: Long,
)

/**
 * 基于 `data.db` 的短期一次性设备注册码管理器，数据库仅保存注册码 SHA-256 摘要。
 */
@Component
class EnrollmentTokenManager(
    private val tokenMapper: DeviceEnrollmentTokenMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val random = SecureRandom()

    /**
     * 签发一个短期有效的一次性设备注册码。
     *
     * @param ttlSeconds 有效时长（秒），必须大于 0
     * @return 包含原始注册码与过期时间的结果
     */
    fun issue(ttlSeconds: Long = DEFAULT_TTL_SECONDS): IssuedEnrollmentToken {
        require(ttlSeconds > 0) { "Enrollment token TTL must be positive" }

        val now = Instant.now().epochSecond
        tokenMapper.deleteExpired(now)

        val rawToken = generateRawToken()
        val expiresAt = now + ttlSeconds
        tokenMapper.insert(
            tokenHash = sha256Hex(rawToken),
            expiresAt = expiresAt,
            createdAt = now,
        )
        return IssuedEnrollmentToken(token = rawToken, expiresAt = expiresAt)
    }

    /**
     * 原子校验并消费一次性注册码，避免并发场景下被重复兑换。
     *
     * @param rawToken 客户端提交的原始注册码
     * @return 注册码存在且未过期时返回 `true`，否则返回 `false`
     */
    fun consume(rawToken: String): Boolean {
        if (rawToken.isBlank()) {
            return false
        }

        val now = Instant.now().epochSecond
        tokenMapper.deleteExpired(now)
        return tokenMapper.consumeValid(sha256Hex(rawToken), now) > 0
    }

    /**
     * 定时清理已过期的设备注册码（已消费的注册码会在兑换时原子删除）。
     */
    @Scheduled(fixedDelay = CLEANUP_INTERVAL_MS)
    fun cleanupExpiredTokens() {
        val deleted = tokenMapper.deleteExpired(Instant.now().epochSecond)
        if (deleted > 0) {
            log.info("Cleaned up {} expired device enrollment tokens", deleted)
        }
    }

    /**
     * 生成 32 字节 URL 安全的随机注册码。
     *
     * @return Base64URL 编码注册码
     */
    private fun generateRawToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * 计算注册码的 SHA-256 十六进制摘要。
     *
     * @param rawToken 原始注册码字符串
     * @return 小写十六进制摘要
     */
    private fun sha256Hex(rawToken: String): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(rawToken.toByteArray(StandardCharsets.UTF_8))
        return HexFormat.of().formatHex(digest)
    }

    companion object {
        private const val TOKEN_BYTES = 32
        const val DEFAULT_TTL_SECONDS = 600L
        private const val CLEANUP_INTERVAL_MS = 300_000L
    }
}
