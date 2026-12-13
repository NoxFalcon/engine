package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TalonSignatureTest {
    @Autowired
    lateinit var registry: DeviceRegistry

    @Autowired
    lateinit var verifier: TalonRequestVerifier

    @Test
    fun `verifies registered device ed25519 signature and rejects tampering or unknown devices`() {
        val signPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val encPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val spkiPublicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(signPair.public.encoded)
        val rawPublicKey =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                signPair.public.encoded.copyOfRange(12, 44),
            )
        val spkiEncKey = Base64.getUrlEncoder().withoutPadding().encodeToString(encPair.public.encoded)

        val timestamp = Instant.now().epochSecond.toString()
        val body = """{"status":"ONLINE"}""".toByteArray()
        val payload = verifier.buildSigningPayload("POST", "/api/v1/devices/heartbeat", timestamp, body)
        val signature =
            Signature
                .getInstance("Ed25519")
                .apply {
                    initSign(signPair.private)
                    update(payload)
                }.sign()
        val signatureB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(signature)

        // 未注册设备校验失败
        assertFalse(
            verifier.verifySignature(
                rawPublicKey = spkiPublicKey,
                method = "POST",
                path = "/api/v1/devices/heartbeat",
                rawTimestamp = timestamp,
                bodyBytes = body,
                rawSignature = signatureB64,
            ),
        )

        // 注册后使用 SPKI 或 32 字节原始公钥均可验签通过
        registry.registerIfAbsent(spkiPublicKey, spkiEncKey, "node-1")
        assertTrue(
            verifier.verifySignature(
                rawPublicKey = spkiPublicKey,
                method = "POST",
                path = "/api/v1/devices/heartbeat",
                rawTimestamp = timestamp,
                bodyBytes = body,
                rawSignature = signatureB64,
            ),
        )
        assertTrue(
            verifier.verifySignature(
                rawPublicKey = rawPublicKey,
                method = "POST",
                path = "/api/v1/devices/heartbeat",
                rawTimestamp = timestamp,
                bodyBytes = body,
                rawSignature = signatureB64,
            ),
        )

        // 请求体、路径或方法被篡改时验签失败
        assertFalse(
            verifier.verifySignature(
                rawPublicKey = spkiPublicKey,
                method = "POST",
                path = "/api/v1/devices/heartbeat",
                rawTimestamp = timestamp,
                bodyBytes = """{"status":"OFFLINE"}""".toByteArray(),
                rawSignature = signatureB64,
            ),
        )
        assertFalse(
            verifier.verifySignature(
                rawPublicKey = spkiPublicKey,
                method = "GET",
                path = "/api/v1/devices/heartbeat",
                rawTimestamp = timestamp,
                bodyBytes = body,
                rawSignature = signatureB64,
            ),
        )
    }

    @Test
    fun `bounded body reader allows payloads within limit and rejects oversized streams`() {
        val withinLimit = ByteArray(16) { 0x41 }
        assertEquals(16, TalonRequestFilter.readBoundedBytes(ByteArrayInputStream(withinLimit), maxBytes = 16).size)

        val oversized = ByteArray(17) { 0x41 }
        assertThrows(RuntimeException::class.java) {
            TalonRequestFilter.readBoundedBytes(ByteArrayInputStream(oversized), maxBytes = 16)
        }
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
