package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.account.AdminAccountInitializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.MediaType
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EnrollmentTokenTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var enrollmentTokenManager: EnrollmentTokenManager

    @Autowired
    lateinit var tokenMapper: DeviceEnrollmentTokenMapper

    private val client = HttpClient.newHttpClient()

    @Test
    fun `enrollment token manager issues one-time tokens and cleans up expired ones`() {
        val issued = enrollmentTokenManager.issue(ttlSeconds = 60)
        assertTrue(issued.token.isNotBlank())

        // 写入一条已过期记录，定时清理应仅移除过期记录而不影响有效注册码
        val past = Instant.now().epochSecond - 10
        tokenMapper.insert(tokenHash = "expired-token-hash", expiresAt = past, createdAt = past - 60)
        enrollmentTokenManager.cleanupExpiredTokens()
        assertEquals(0, tokenMapper.deleteExpired(Instant.now().epochSecond))

        assertTrue(enrollmentTokenManager.consume(issued.token))
        // 同一注册码禁止重复消费
        assertFalse(enrollmentTokenManager.consume(issued.token))
        assertFalse(enrollmentTokenManager.consume(" "))
    }

    @Test
    fun `requires auth and issues enrollment token with 201 Created`() {
        val endpoint = URI.create("http://localhost:$port/api/v1/devices/tokens")

        // 未携带管理员令牌返回 401
        val unauthReq =
            HttpRequest
                .newBuilder(endpoint)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        val unauthResp = client.send(unauthReq, HttpResponse.BodyHandlers.ofString())
        assertEquals(401, unauthResp.statusCode())

        // 登录获取管理员令牌后签发成功，返回 201 Created
        val adminToken = loginAsAdmin()
        val createReq =
            HttpRequest
                .newBuilder(endpoint)
                .header("Authorization", "Bearer $adminToken")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        val createResp = client.send(createReq, HttpResponse.BodyHandlers.ofString())
        assertEquals(201, createResp.statusCode())

        val json = objectMapper.readTree(createResp.body())
        assertEquals("OK", json["code"].asText())
        assertTrue(json["data"]["token"].asText().isNotBlank())
        assertTrue(json["data"]["expiresAt"].asLong() > 0)
    }

    private fun loginAsAdmin(): String {
        val secretFile =
            tempHomeDir
                .resolve(AdminAccountInitializer.SECRETS_DIR)
                .resolve(AdminAccountInitializer.ADMIN_SECRET_FILE)
        val password = Files.readString(secretFile).trim()
        val loginReq =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/auth/login"))
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(mapOf("username" to "admin", "password" to password)),
                    ),
                ).build()
        val loginResp = client.send(loginReq, HttpResponse.BodyHandlers.ofString())
        assertEquals(200, loginResp.statusCode())
        return objectMapper.readTree(loginResp.body())["data"]["token"].asText()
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
