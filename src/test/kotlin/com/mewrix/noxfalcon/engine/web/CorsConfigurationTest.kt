package com.mewrix.noxfalcon.engine.web

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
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
class CorsConfigurationTest {
    @LocalServerPort
    var port: Int = 0

    private val client = HttpClient.newHttpClient()

    @Test
    fun `handles preflight and attaches cors headers on unauthorized responses`() {
        val origin = "http://localhost:5173"

        // 预检请求放行并返回 CORS 响应头
        val preflightReq =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/auth/login"))
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "Content-Type,Authorization")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .build()
        val preflightResp = client.send(preflightReq, HttpResponse.BodyHandlers.ofString())
        assertEquals(
            200,
            preflightResp.statusCode(),
            "body=${preflightResp.body()}, headers=${preflightResp.headers().map()}",
        )
        val allowOrigin = preflightResp.headers().firstValue("Access-Control-Allow-Origin").orElse(null)
        assertTrue(allowOrigin == "*" || allowOrigin == origin, "allowOrigin=$allowOrigin")
        assertTrue(
            preflightResp
                .headers()
                .firstValue("Access-Control-Allow-Methods")
                .orElse("")
                .contains("POST"),
        )

        // 鉴权拦截器返回 401 时同样携带 CORS 响应头，避免前端无法读取错误体
        val unauthReq =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/devices/tokens"))
                .header("Origin", origin)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        val unauthResp = client.send(unauthReq, HttpResponse.BodyHandlers.ofString())
        assertEquals(401, unauthResp.statusCode())
        val unauthAllowOrigin = unauthResp.headers().firstValue("Access-Control-Allow-Origin").orElse(null)
        assertTrue(unauthAllowOrigin == "*" || unauthAllowOrigin == origin, "allowOrigin=$unauthAllowOrigin")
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
