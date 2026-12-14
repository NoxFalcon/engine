package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletionException

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TalonWebSocketTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var deviceRegistry: DeviceRegistry

    @Autowired
    lateinit var talonRequestVerifier: TalonRequestVerifier

    @Autowired
    lateinit var talonWebSocketHandler: TalonWebSocketHandler

    private val client = HttpClient.newHttpClient()

    @Test
    fun `rejects unauthenticated websocket handshake and tracks authenticated device lifecycle`() {
        val wsUri = URI.create("ws://localhost:$port${TalonWebSocketHandler.WS_PATH}")

        // 未携带时间戳与签名的握手应被 TalonRequestFilter 拒绝并返回 401
        val rejected =
            runCatching {
                client
                    .newWebSocketBuilder()
                    .buildAsync(wsUri, object : WebSocket.Listener {})
                    .join()
            }.exceptionOrNull()
        assertTrue(rejected is CompletionException)
        val handshakeEx = rejected?.cause as? WebSocketHandshakeException
        assertEquals(401, handshakeEx?.response?.statusCode())

        // 注册设备并使用 Ed25519 私钥签名握手请求
        val signPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val encPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val publicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(signPair.public.encoded)
        val encPublicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(encPair.public.encoded)
        deviceRegistry.registerIfAbsent(publicKey, encPublicKey, "ws-node-1")

        val timestamp = Instant.now().epochSecond.toString()
        val payload =
            talonRequestVerifier.buildSigningPayload(
                method = "GET",
                path = TalonWebSocketHandler.WS_PATH,
                timestamp = timestamp,
                bodyBytes = ByteArray(0),
            )
        val signature =
            Signature
                .getInstance("Ed25519")
                .apply {
                    initSign(signPair.private)
                    update(payload)
                }.sign()
        val signatureB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(signature)

        val ws =
            client
                .newWebSocketBuilder()
                .header(TalonRequestVerifier.TIMESTAMP_HEADER, timestamp)
                .header(TalonRequestVerifier.PUBLIC_KEY_HEADER, publicKey)
                .header(TalonRequestVerifier.SIGNATURE_HEADER, signatureB64)
                .buildAsync(wsUri, object : WebSocket.Listener {})
                .join()

        // 等待服务端异步触发 afterConnectionEstablished 并注册在线会话
        val connectDeadline = System.currentTimeMillis() + 2000
        while (!talonWebSocketHandler.isOnline(publicKey) && System.currentTimeMillis() < connectDeadline) {
            Thread.sleep(20)
        }
        assertTrue(talonWebSocketHandler.isOnline(publicKey))

        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join()
        // 等待服务端异步处理关闭帧并清理活跃连接表
        val closeDeadline = System.currentTimeMillis() + 2000
        while (talonWebSocketHandler.isOnline(publicKey) && System.currentTimeMillis() < closeDeadline) {
            Thread.sleep(20)
        }
        assertFalse(talonWebSocketHandler.isOnline(publicKey))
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
