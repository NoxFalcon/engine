package com.mewrix.noxfalcon.engine.session

import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.HexFormat

/**
 * 签发给客户端的会话令牌结果。
 *
 * @property token 不透明原始令牌（仅在创建时返回一次）
 * @property expiresAt 过期时间（Unix 秒）
 */
data class IssuedSession(
    val token: String,
    val expiresAt: Long,
)

/**
 * 基于不透明随机令牌的会话管理器，数据库仅保存令牌 SHA-256 摘要。
 */
@Component
class SessionManager(
    private val sessionMapper: SessionMapper,
) {
    private val random = SecureRandom()

    /**
     * 创建新会话并返回原始 Bearer 令牌。
     *
     * @param ttlSeconds 有效时长（秒），必须大于 0
     * @return 包含原始令牌与过期时间的结果
     */
    fun createSession(ttlSeconds: Long = DEFAULT_TTL_SECONDS): IssuedSession {
        require(ttlSeconds > 0) { "Session TTL must be positive" }

        val rawToken = generateRawToken()
        val now = Instant.now().epochSecond
        val expiresAt = now + ttlSeconds

        sessionMapper.insert(
            tokenHash = sha256Hex(rawToken),
            createdAt = now,
            expiresAt = expiresAt,
        )
        return IssuedSession(token = rawToken, expiresAt = expiresAt)
    }

    /**
     * 校验原始令牌是否有效；有效时按滑动窗口自动续期，若已过期则清理并返回 `false`。
     *
     * @param rawToken 客户端提交的原始令牌
     * @return 有效返回 `true`
     */
    fun verify(rawToken: String): Boolean {
        if (rawToken.isBlank()) {
            return false
        }

        val tokenHash = sha256Hex(rawToken)
        val record = sessionMapper.findByTokenHash(tokenHash) ?: return false
        val now = Instant.now().epochSecond

        // 惰性清理已过期会话，避免无效记录长期堆积
        if (record.expiresAt <= now) {
            sessionMapper.deleteByTokenHash(tokenHash)
            return false
        }

        // 滑动窗口续期：仅在延长后确实大于当前过期时间时写库，减少同秒内重复更新
        val renewedExpiresAt = now + DEFAULT_TTL_SECONDS
        if (renewedExpiresAt > record.expiresAt) {
            sessionMapper.updateExpiresAt(tokenHash, renewedExpiresAt)
        }

        return true
    }

    /**
     * 吊销单个令牌（用于退出登录）。
     *
     * @param rawToken 客户端提交的原始令牌
     */
    fun revoke(rawToken: String) {
        if (rawToken.isBlank()) {
            return
        }
        sessionMapper.deleteByTokenHash(sha256Hex(rawToken))
    }

    /**
     * 吊销全部会话。
     */
    fun revokeAll() {
        sessionMapper.deleteAll()
    }

    /**
     * 生成 32 字节 URL 安全的随机不透明令牌。
     *
     * @return Base64URL 编码令牌
     */
    private fun generateRawToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * 计算令牌的 SHA-256 十六进制摘要，避免数据库明文落盘。
     *
     * @param rawToken 原始令牌字符串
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
        const val DEFAULT_TTL_SECONDS: Long = 30L * 60
        private const val TOKEN_BYTES = 32
    }
}
