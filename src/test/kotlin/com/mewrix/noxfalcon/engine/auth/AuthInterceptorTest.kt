package com.mewrix.noxfalcon.engine.auth

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.session.SessionManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuthInterceptorTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var sessionManager: SessionManager

    private val client = HttpClient.newHttpClient()

    @Test
    fun `rejects missing or invalid bearer token and allows valid token`() {
        val protectedUri = URI.create("http://localhost:$port/api/v1/protected-check")

        // 无令牌与无效令牌均应被拦截返回 401
        val missingRes =
            client.send(
                HttpRequest.newBuilder(protectedUri).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, missingRes.statusCode())
        assertTrue(missingRes.body().contains("UNAUTHORIZED"))
        assertTrue(missingRes.body().contains("unauthorized"))

        val invalidRes =
            client.send(
                HttpRequest
                    .newBuilder(protectedUri)
                    .header("Authorization", "Bearer invalid-token")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, invalidRes.statusCode())

        // 合法令牌应放行进入路由（当前无对应端点故返回 404，而非 401）
        val issued = sessionManager.createSession()
        val validRes =
            client.send(
                HttpRequest
                    .newBuilder(protectedUri)
                    .header("Authorization", "Bearer ${issued.token}")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(404, validRes.statusCode())

        // 非生产环境 /api/openapi.json 无需令牌即可访问
        val openApiRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/openapi.json"))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, openApiRes.statusCode())
        assertTrue(openApiRes.body().contains("\"openapi\""))
        assertTrue(openApiRes.body().contains("NoxFalcon Engine API"))
        assertTrue(openApiRes.body().contains("bearerAuth"))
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
