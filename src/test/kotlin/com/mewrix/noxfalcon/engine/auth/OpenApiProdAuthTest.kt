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
class OpenApiProdAuthTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var sessionManager: SessionManager

    private val client = HttpClient.newHttpClient()

    @Test
    fun `requires authentication for openapi json under prod profile`() {
        val uri = URI.create("http://localhost:$port/api/openapi.json")

        val unauthRes =
            client.send(
                HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, unauthRes.statusCode())

        val token = sessionManager.createSession().token
        val authRes =
            client.send(
                HttpRequest
                    .newBuilder(uri)
                    .header("Authorization", "Bearer $token")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, authRes.statusCode())
        assertTrue(authRes.body().contains("\"openapi\""))
    }

    companion object {
        @TempDir
        @JvmStatic
        lateinit var tempHomeDir: Path

        @JvmStatic
        @DynamicPropertySource
        fun registerEnv(registry: DynamicPropertyRegistry) {
            registry.add(AppContextConfiguration.HOME_ENV) { tempHomeDir.toString() }
            registry.add(AppContextConfiguration.ENV_VAR) { "prod" }
        }
    }
}
