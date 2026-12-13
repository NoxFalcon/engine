package com.mewrix.noxfalcon.engine.auth

import com.mewrix.noxfalcon.engine.AppContext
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuthControllerTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var appContext: AppContext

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
            appContext.home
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

        // 未携带令牌访问 /me 返回 401，携带有效令牌返回当前用户名 admin
        val meUri = URI.create("http://localhost:$port/api/v1/auth/me")
        val unauthMeRes =
            client.send(
                HttpRequest.newBuilder(meUri).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, unauthMeRes.statusCode())

        val meRes =
            client.send(
                HttpRequest
                    .newBuilder(meUri)
                    .header("Authorization", "Bearer $token")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, meRes.statusCode())
        assertEquals("admin", objectMapper.readTree(meRes.body())["data"]["username"].asString())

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

        // 重新登录后修改密码，并验证旧令牌与旧密码同时失效
        val reloginRes =
            postJson(
                loginUri,
                objectMapper.writeValueAsString(mapOf("username" to "admin", "password" to initialPassword)),
            )
        val activeToken =
            objectMapper
                .readTree(reloginRes.body())
                .get("data")
                .get("token")
                .asString()
        val credentialsUri = URI.create("http://localhost:$port/api/v1/auth/credentials")

        // 新用户名与新密码同时为空返回 400
        val emptyUpdateRes =
            sendJson(
                "PATCH",
                credentialsUri,
                objectMapper.writeValueAsString(
                    mapOf(
                        "currentPassword" to initialPassword,
                        "newUsername" to "  ",
                        "newPassword" to "",
                    ),
                ),
                activeToken,
            )
        assertEquals(400, emptyUpdateRes.statusCode())
        assertTrue(emptyUpdateRes.body().contains("EMPTY_CREDENTIALS_UPDATE"))

        val weakRes =
            sendJson(
                "PATCH",
                credentialsUri,
                objectMapper.writeValueAsString(mapOf("currentPassword" to initialPassword, "newPassword" to "123")),
                activeToken,
            )
        assertEquals(400, weakRes.statusCode())
        assertTrue(weakRes.body().contains("WEAK_PASSWORD"))

        val wrongOldRes =
            sendJson(
                "PATCH",
                credentialsUri,
                objectMapper.writeValueAsString(
                    mapOf("currentPassword" to "wrong-old", "newPassword" to "NewPass123!"),
                ),
                activeToken,
            )
        assertEquals(400, wrongOldRes.statusCode())
        assertTrue(wrongOldRes.body().contains("INVALID_CURRENT_PASSWORD"))

        // 仅修改密码（newUsername 留空保持不变）
        val changeRes =
            sendJson(
                "PATCH",
                credentialsUri,
                objectMapper.writeValueAsString(
                    mapOf("currentPassword" to initialPassword, "newUsername" to "", "newPassword" to "NewPass123!"),
                ),
                activeToken,
            )
        assertEquals(200, changeRes.statusCode())

        // 旧令牌已被全量吊销
        val revokedCheck =
            client.send(
                HttpRequest
                    .newBuilder(logoutUri)
                    .header("Authorization", "Bearer $activeToken")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, revokedCheck.statusCode())

        // 旧密码失效，新密码与原用户名可正常登录
        val oldPassLogin =
            postJson(
                loginUri,
                objectMapper.writeValueAsString(mapOf("username" to "admin", "password" to initialPassword)),
            )
        assertEquals(401, oldPassLogin.statusCode())

        val newPassLogin =
            postJson(
                loginUri,
                objectMapper.writeValueAsString(mapOf("username" to "admin", "password" to "NewPass123!")),
            )
        assertEquals(200, newPassLogin.statusCode())

        // 仅修改用户名（newPassword 留空保持不变）
        val postChangeToken =
            objectMapper
                .readTree(newPassLogin.body())
                .get("data")
                .get("token")
                .asString()
        val renameRes =
            sendJson(
                "PATCH",
                credentialsUri,
                objectMapper.writeValueAsString(mapOf("currentPassword" to "NewPass123!", "newUsername" to "nox")),
                postChangeToken,
            )
        assertEquals(200, renameRes.statusCode())

        val oldUsernameLogin =
            postJson(
                loginUri,
                objectMapper.writeValueAsString(mapOf("username" to "admin", "password" to "NewPass123!")),
            )
        assertEquals(401, oldUsernameLogin.statusCode())

        val newUsernameLogin =
            postJson(
                loginUri,
                objectMapper.writeValueAsString(mapOf("username" to "nox", "password" to "NewPass123!")),
            )
        assertEquals(200, newUsernameLogin.statusCode())

        // 同时修改用户名与密码，两者均应生效
        val bothToken =
            objectMapper
                .readTree(newUsernameLogin.body())
                .get("data")
                .get("token")
                .asString()
        val bothUpdateRes =
            sendJson(
                "PATCH",
                credentialsUri,
                objectMapper.writeValueAsString(
                    mapOf(
                        "currentPassword" to "NewPass123!",
                        "newUsername" to "nox2",
                        "newPassword" to "NewPass456!",
                    ),
                ),
                bothToken,
            )
        assertEquals(200, bothUpdateRes.statusCode())

        val bothLoginRes =
            postJson(
                loginUri,
                objectMapper.writeValueAsString(mapOf("username" to "nox2", "password" to "NewPass456!")),
            )
        assertEquals(200, bothLoginRes.statusCode())
    }

    private fun sendJson(
        method: String,
        uri: URI,
        json: String,
        bearerToken: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .method(method, HttpRequest.BodyPublishers.ofString(json))
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer $bearerToken")
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun postJson(
        uri: URI,
        json: String,
        bearerToken: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(json))
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer $bearerToken")
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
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
