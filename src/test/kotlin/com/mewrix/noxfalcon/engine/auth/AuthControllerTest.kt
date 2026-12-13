package com.mewrix.noxfalcon.engine.auth

import com.mewrix.noxfalcon.engine.EngineHome
import com.mewrix.noxfalcon.engine.EngineHomeConfiguration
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuthControllerTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var engineHome: EngineHome

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private val client = HttpClient.newHttpClient()

    @Test
    fun `logs in with initial admin password and revokes token on logout`() {
        val loginUri = URI.create("http://localhost:$port/api/v1/auth/login")
        val logoutUri = URI.create("http://localhost:$port/api/v1/auth/logout")

        // 空参数返回 400（默认英文）
        val badRes = postJson(loginUri, """{"username":"","password":""}""")
        assertEquals(400, badRes.statusCode())
        assertTrue(badRes.body().contains("BLANK_CREDENTIALS"))
        assertTrue(badRes.body().contains("username and password must not be blank"))

        // 错误密码携带中文请求头返回 401 中文提示
        val wrongRes =
            client.send(
                HttpRequest
                    .newBuilder(loginUri)
                    .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .header("Accept-Language", "zh-CN")
                    .POST(HttpRequest.BodyPublishers.ofString("""{"username":"admin","password":"wrong"}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, wrongRes.statusCode())
        assertTrue(wrongRes.body().contains("INVALID_CREDENTIALS"))
        assertTrue(wrongRes.body().contains("用户名或密码错误"))
        assertFalse(wrongRes.body().contains("httpStatus"))

        // 使用主目录 secrets 下的初始密码登录成功
        val secretFile =
            engineHome
                .resolve(AdminAccountInitializer.SECRETS_DIR)
                .resolve(AdminAccountInitializer.ADMIN_SECRET_FILE)
        val initialPassword = Files.readString(secretFile)

        val loginRes =
            postJson(
                loginUri,
                objectMapper.writeValueAsString(mapOf("username" to "admin", "password" to initialPassword)),
            )
        assertEquals(200, loginRes.statusCode())
        val tree = objectMapper.readTree(loginRes.body())
        assertEquals("OK", tree.get("code").asString())
        val token = tree.get("data").get("token").asString()
        assertTrue(token.isNotBlank())

        // 登出后令牌立即失效，再次请求返回 401
        val logoutRes =
            client.send(
                HttpRequest
                    .newBuilder(logoutUri)
                    .header("Authorization", "Bearer $token")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, logoutRes.statusCode())

        val secondLogoutRes =
            client.send(
                HttpRequest
                    .newBuilder(logoutUri)
                    .header("Authorization", "Bearer $token")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, secondLogoutRes.statusCode())
    }

    private fun postJson(
        uri: URI,
        json: String,
    ): HttpResponse<String> =
        client.send(
            HttpRequest
                .newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    companion object {
        @TempDir
        @JvmStatic
        lateinit var tempHomeDir: Path

        @JvmStatic
        @DynamicPropertySource
        fun registerHome(registry: DynamicPropertyRegistry) {
            registry.add(EngineHomeConfiguration.HOME_ENV) { tempHomeDir.toString() }
        }
    }
}
