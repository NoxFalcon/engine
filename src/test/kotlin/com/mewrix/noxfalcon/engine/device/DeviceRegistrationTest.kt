package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.account.AdminAccountInitializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
import java.security.KeyPairGenerator
import java.time.Instant
import java.util.Base64

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DeviceRegistrationTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var deviceRegistry: DeviceRegistry

    private val client = HttpClient.newHttpClient()

    @Test
    fun `registers device with enrollment token and talon ed25519 identity`() {
        val adminToken = loginAsAdmin()
        val enrollmentToken = issueEnrollmentToken(adminToken)

        val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val spkiPublicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(keyPair.public.encoded)
        val encKeyPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val spkiEncPublicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(encKeyPair.public.encoded)
        val otherKeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val otherPublicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(otherKeyPair.public.encoded)
        val registerUri = URI.create("http://localhost:$port/api/v1/talon/register")
        val nowTimestamp = Instant.now().epochSecond.toString()

        // 缺少或过期的时间戳返回 401 且不消耗一次性注册码
        val missingTsRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to enrollmentToken,
                    "name" to "workstation-1",
                    "publicKey" to spkiPublicKey,
                    "encPublicKey" to spkiEncPublicKey,
                ),
            )
        assertEquals(401, missingTsRes.statusCode())
        assertTrue(missingTsRes.body().contains("INVALID_TIMESTAMP"))

        val expiredTsRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to enrollmentToken,
                    "name" to "workstation-1",
                    "publicKey" to spkiPublicKey,
                    "encPublicKey" to spkiEncPublicKey,
                ),
                talonTimestamp = (Instant.now().epochSecond - 600).toString(),
            )
        assertEquals(401, expiredTsRes.statusCode())
        assertTrue(expiredTsRes.body().contains("INVALID_TIMESTAMP"))

        val futureTsRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to enrollmentToken,
                    "name" to "workstation-1",
                    "publicKey" to spkiPublicKey,
                    "encPublicKey" to spkiEncPublicKey,
                ),
                talonTimestamp = (Instant.now().epochSecond + 600).toString(),
            )
        assertEquals(401, futureTsRes.statusCode())
        assertTrue(futureTsRes.body().contains("INVALID_TIMESTAMP"))

        // 非法公钥或加密公钥返回 400 且不消耗一次性注册码
        val badKeyRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to enrollmentToken,
                    "name" to "workstation-1",
                    "publicKey" to "not-a-valid-ed25519-key",
                    "encPublicKey" to spkiEncPublicKey,
                ),
                talonTimestamp = nowTimestamp,
            )
        assertEquals(400, badKeyRes.statusCode())
        assertTrue(badKeyRes.body().contains("INVALID_DEVICE_REQUEST"))

        val badEncKeyRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to enrollmentToken,
                    "name" to "workstation-1",
                    "publicKey" to spkiPublicKey,
                    "encPublicKey" to spkiPublicKey,
                ),
                talonTimestamp = nowTimestamp,
            )
        assertEquals(400, badEncKeyRes.statusCode())
        assertTrue(badEncKeyRes.body().contains("INVALID_DEVICE_REQUEST"))

        // 正确参数无需管理员令牌即可注册成功，返回 201 Created
        val registerRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to enrollmentToken,
                    "name" to "workstation-1",
                    "publicKey" to spkiPublicKey,
                    "encPublicKey" to spkiEncPublicKey,
                ),
                talonTimestamp = nowTimestamp,
            )
        assertEquals(201, registerRes.statusCode())

        val json = objectMapper.readTree(registerRes.body())
        assertEquals("OK", json["code"].asString())
        assertEquals(spkiPublicKey, json["data"]["publicKey"].asString())
        assertEquals(spkiEncPublicKey, json["data"]["encPublicKey"].asString())
        assertEquals("workstation-1", json["data"]["name"].asString())
        assertNotNull(deviceRegistry.findByPublicKey(spkiPublicKey))

        // 同一注册码不可重复用于新设备
        val replayRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to enrollmentToken,
                    "name" to "workstation-2",
                    "publicKey" to otherPublicKey,
                    "encPublicKey" to spkiEncPublicKey,
                ),
                talonTimestamp = nowTimestamp,
            )
        assertEquals(401, replayRes.statusCode())
        assertTrue(replayRes.body().contains("INVALID_ENROLLMENT_TOKEN"))

        // 同一公钥再次注册返回 409 Conflict
        val freshToken = issueEnrollmentToken(adminToken)
        val duplicateRes =
            postJson(
                registerUri,
                mapOf(
                    "enrollmentToken" to freshToken,
                    "name" to "workstation-1",
                    "publicKey" to spkiPublicKey,
                    "encPublicKey" to spkiEncPublicKey,
                ),
                talonTimestamp = nowTimestamp,
            )
        assertEquals(409, duplicateRes.statusCode())
        assertTrue(duplicateRes.body().contains("DEVICE_ALREADY_EXISTS"))

        // 管理员查询设备列表：未鉴权返回 401，携带管理员令牌返回已注册设备
        val devicesUri = URI.create("http://localhost:$port/api/v1/devices")
        val unauthListRes =
            client.send(
                HttpRequest.newBuilder(devicesUri).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(401, unauthListRes.statusCode())

        val listRes =
            client.send(
                HttpRequest
                    .newBuilder(devicesUri)
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, listRes.statusCode())
        val listJson = objectMapper.readTree(listRes.body())
        assertEquals("OK", listJson["code"].asString())
        assertEquals(1, listJson["data"].size())
        assertEquals(spkiPublicKey, listJson["data"][0]["id"].asString())
        assertEquals("workstation-1", listJson["data"][0]["name"].asString())
        assertEquals(false, listJson["data"][0]["online"].asBoolean())
        assertTrue(listJson["data"][0]["publicKey"] == null)
        assertTrue(listJson["data"][0]["registeredAt"] == null)
        assertTrue(listJson["data"][0]["encPublicKey"] == null)

        // 查询单个设备详情：命中返回 200，不存在返回 404
        val detailUri = URI.create("http://localhost:$port/api/v1/devices/$spkiPublicKey")
        val detailRes =
            client.send(
                HttpRequest
                    .newBuilder(detailUri)
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, detailRes.statusCode())
        val detailJson = objectMapper.readTree(detailRes.body())
        assertEquals(spkiPublicKey, detailJson["data"]["id"].asString())
        assertEquals("workstation-1", detailJson["data"]["name"].asString())
        assertEquals(false, detailJson["data"]["online"].asBoolean())
        assertTrue(detailJson["data"]["registeredAt"].asLong() > 0)
        assertTrue(detailJson["data"]["os"].isNull)
        assertTrue(detailJson["data"]["lastSeenAt"].isNull)
        assertTrue(detailJson["data"]["updatedAt"] == null)

        // 重命名设备：空白名称返回 400，合法名称返回 200 且详情名称更新
        val blankRenameRes =
            client.send(
                HttpRequest
                    .newBuilder(detailUri)
                    .header("Authorization", "Bearer $adminToken")
                    .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString("""{"name":"   "}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(400, blankRenameRes.statusCode())

        val renameRes =
            client.send(
                HttpRequest
                    .newBuilder(detailUri)
                    .header("Authorization", "Bearer $adminToken")
                    .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString("""{"name":"workstation-renamed"}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, renameRes.statusCode())
        val renameJson = objectMapper.readTree(renameRes.body())
        assertEquals("workstation-renamed", renameJson["data"]["name"].asString())

        val missingDetailRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/devices/$otherPublicKey"))
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(404, missingDetailRes.statusCode())
        assertTrue(missingDetailRes.body().contains("DEVICE_NOT_FOUND"))

        // 删除设备后，再次查询或删除均返回 404，列表清空
        val deleteRes =
            client.send(
                HttpRequest
                    .newBuilder(detailUri)
                    .header("Authorization", "Bearer $adminToken")
                    .DELETE()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, deleteRes.statusCode())

        val afterDeleteDetail =
            client.send(
                HttpRequest
                    .newBuilder(detailUri)
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(404, afterDeleteDetail.statusCode())

        val afterDeleteList =
            client.send(
                HttpRequest
                    .newBuilder(devicesUri)
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, afterDeleteList.statusCode())
        assertEquals(0, objectMapper.readTree(afterDeleteList.body())["data"].size())
    }

    private fun issueEnrollmentToken(adminToken: String): String {
        val req =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/devices/tokens"))
                .header("Authorization", "Bearer $adminToken")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofString())
        assertEquals(201, resp.statusCode())
        return objectMapper.readTree(resp.body())["data"]["token"].asString()
    }

    private fun loginAsAdmin(): String {
        val secretFile =
            tempHomeDir
                .resolve(AdminAccountInitializer.SECRETS_DIR)
                .resolve(AdminAccountInitializer.ADMIN_SECRET_FILE)
        val password = Files.readString(secretFile).trim()
        val loginRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/auth/login"),
                mapOf("username" to "admin", "password" to password),
            )
        assertEquals(200, loginRes.statusCode())
        return objectMapper.readTree(loginRes.body())["data"]["token"].asString()
    }

    private fun postJson(
        uri: URI,
        payload: Any,
        talonTimestamp: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
        if (talonTimestamp != null) {
            builder.header(TalonRequestVerifier.TIMESTAMP_HEADER, talonTimestamp)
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
