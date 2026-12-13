package com.mewrix.noxfalcon.engine.session

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Path
import java.time.Instant

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SessionManagerTest {
    @Autowired
    lateinit var sessionManager: SessionManager

    @Autowired
    lateinit var sessionMapper: SessionMapper

    @Test
    fun `creates verifies and revokes opaque session token`() {
        val issued = sessionManager.createSession()

        assertTrue(sessionManager.verify(issued.token))
        assertFalse(sessionManager.verify("invalid-token"))
        // 数据库中仅存摘要，不存储明文令牌
        assertNull(sessionMapper.findByTokenHash(issued.token))
        assertNotEquals(0L, issued.expiresAt)

        sessionManager.revoke(issued.token)
        assertFalse(sessionManager.verify(issued.token))
    }

    @Test
    fun `rejects non-positive ttl and cleans up expired session`() {
        assertThrows(IllegalArgumentException::class.java) {
            sessionManager.createSession(ttlSeconds = 0)
        }

        val expired = sessionManager.createSession(ttlSeconds = 60)
        val tokenHash =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(expired.token.toByteArray())
                .joinToString("") { "%02x".format(it) }
        val record = sessionMapper.findByTokenHash(tokenHash)!!

        // 验证有效会话在 verify 后会按滑动窗口向后续期
        assertTrue(sessionManager.verify(expired.token))
        val renewed = sessionMapper.findByTokenHash(tokenHash)!!
        assertTrue(renewed.expiresAt > record.expiresAt)

        sessionMapper.deleteByTokenHash(record.tokenHash)
        sessionMapper.insert(
            tokenHash = record.tokenHash,
            createdAt = record.createdAt,
            expiresAt = Instant.now().epochSecond - 1,
        )

        assertFalse(sessionManager.verify(expired.token))
        assertNull(sessionMapper.findByTokenHash(record.tokenHash))
    }

    companion object {
        @TempDir
        @JvmStatic
        lateinit var tempHomeDir: Path

        @JvmStatic
        @DynamicPropertySource
        fun registerHome(registry: DynamicPropertyRegistry) {
            registry.add(AppContextConfiguration.HOME_ENV) { tempHomeDir.toString() }
        }
    }
}
