package com.mewrix.noxfalcon.engine.web

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.session.SessionManager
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
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GlobalExceptionHandlerTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var sessionManager: SessionManager

    private val client = HttpClient.newHttpClient()

    @Test
    fun `normalizes bad json and missing route without leaking internal details`() {
        val badJsonRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/auth/login"))
                    .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofString("{invalid-json"))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(400, badJsonRes.statusCode())
        assertTrue(badJsonRes.body().contains("BAD_REQUEST"))
        assertFalse(badJsonRes.body().contains("Jackson"))

        val token = sessionManager.createSession().token
        val notFoundRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/does-not-exist"))
                    .header("Authorization", "Bearer $token")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(404, notFoundRes.statusCode())
        assertTrue(notFoundRes.body().contains("NOT_FOUND"))
        assertFalse(notFoundRes.body().contains("NoResourceFoundException"))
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
