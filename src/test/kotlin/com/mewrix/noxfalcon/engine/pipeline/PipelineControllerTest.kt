package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.account.AdminAccountInitializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
class PipelineControllerTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private val client = HttpClient.newHttpClient()

    @Test
    fun `supports pipeline CRUD lifecycle`() {
        val token = loginAsAdmin()
        val baseUri = "http://localhost:$port/api/v1/pipelines"

        // 创建
        val createRes =
            sendJson(
                method = "POST",
                uri = URI.create(baseUri),
                token = token,
                body =
                    mapOf(
                        "name" to "deploy-api",
                        "description" to "Deploy service",
                        "script" to "pipeline {}",
                    ),
            )
        assertEquals(201, createRes.statusCode())
        val createdData = objectMapper.readTree(createRes.body())["data"]
        val id = createdData["id"].asString()
        assertNotNull(id)
        assertEquals("deploy-api", createdData["name"].asString())

        // 列表查询
        val listRes = sendGet(URI.create(baseUri), token)
        assertEquals(200, listRes.statusCode())
        val listData = objectMapper.readTree(listRes.body())["data"]
        assertEquals(1, listData.size())
        assertEquals(id, listData[0]["id"].asString())

        // 详情查询
        val detailRes = sendGet(URI.create("$baseUri/$id"), token)
        assertEquals(200, detailRes.statusCode())
        assertEquals("pipeline {}", objectMapper.readTree(detailRes.body())["data"]["script"].asString())

        // 更新（脚本声明 name 与 description 时覆盖入参并锁定）
        val updateRes =
            sendJson(
                method = "PUT",
                uri = URI.create("$baseUri/$id"),
                token = token,
                body =
                    mapOf(
                        "name" to "deploy-api-v2",
                        "description" to "Form description",
                        "script" to
                            """
                            pipeline {
                                name 'dsl-override-name'
                                description 'DSL description'
                                agent {
                                    name 'wsl'
                                }
                                triggers {
                                    manual()
                                }
                            }
                            """.trimIndent(),
                    ),
            )
        assertEquals(200, updateRes.statusCode())
        val updatedData = objectMapper.readTree(updateRes.body())["data"]
        assertEquals("dsl-override-name", updatedData["name"].asString())
        assertEquals("DSL description", updatedData["description"].asString())
        assertEquals(true, updatedData["nameLocked"].asBoolean())
        assertEquals(true, updatedData["descriptionLocked"].asBoolean())
        assertEquals(1, updatedData["triggers"].size())
        assertEquals("MANUAL", updatedData["triggers"][0].asString())

        // 删除后查询返回 404
        val deleteRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("$baseUri/$id"))
                    .header("Authorization", "Bearer $token")
                    .DELETE()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, deleteRes.statusCode())
        assertEquals(404, sendGet(URI.create("$baseUri/$id"), token).statusCode())
    }

    @Test
    fun `lists supported dsl completions`() {
        val token = loginAsAdmin()
        val res = sendGet(URI.create("http://localhost:$port/api/v1/pipelines/completions"), token)
        assertEquals(200, res.statusCode())

        val data = objectMapper.readTree(res.body())["data"]
        val labels = (0 until data.size()).map { data[it]["label"].asString() }
        assertEquals(listOf("pipeline", "name", "description", "agent", "name", "triggers", "manual"), labels)
    }

    @Test
    fun `rejects invalid groovy or dsl script on create and update`() {
        val token = loginAsAdmin()
        val baseUri = "http://localhost:$port/api/v1/pipelines"

        // 创建时拒绝缺少 pipeline 块的脚本、非法 agent 配置与沙箱违规脚本
        for (badScript in listOf(
            "def x = 1",
            "System.exit(1)",
            "pipeline { agent {} }",
            "pipeline { agent { name '' } }",
        )) {
            val res =
                sendJson(
                    method = "POST",
                    uri = URI.create(baseUri),
                    token = token,
                    body = mapOf("name" to "invalid-pipe", "script" to badScript),
                )
            assertEquals(400, res.statusCode())
            assertEquals("INVALID_PIPELINE_SCRIPT", objectMapper.readTree(res.body())["code"].asString())
        }

        // 验证 DSL 校验错误支持中文国际化返回
        val zhRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create(baseUri))
                    .header("Authorization", "Bearer $token")
                    .header("Accept-Language", "zh-CN")
                    .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .POST(
                        HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(
                                mapOf(
                                    "name" to "i18n-pipe",
                                    "script" to "pipeline { agent {} }",
                                ),
                            ),
                        ),
                    ).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(400, zhRes.statusCode())
        assertEquals(
            "流水线脚本语法或 DSL 校验失败: 'agent' 块必须声明 'name'",
            objectMapper.readTree(zhRes.body())["message"].asString(),
        )

        // 先创建合法流水线，再验证更新时同样拦截非法脚本
        val createRes =
            sendJson(
                method = "POST",
                uri = URI.create(baseUri),
                token = token,
                body = mapOf("name" to "valid-pipe", "script" to "pipeline {}"),
            )
        assertEquals(201, createRes.statusCode())
        val id = objectMapper.readTree(createRes.body())["data"]["id"].asString()

        val updateRes =
            sendJson(
                method = "PUT",
                uri = URI.create("$baseUri/$id"),
                token = token,
                body = mapOf("name" to "valid-pipe", "script" to "def x = 1"),
            )
        assertEquals(400, updateRes.statusCode())
        assertEquals("INVALID_PIPELINE_SCRIPT", objectMapper.readTree(updateRes.body())["code"].asString())
    }

    @Test
    fun `rejects blank name or script`() {
        val token = loginAsAdmin()
        val res =
            sendJson(
                method = "POST",
                uri = URI.create("http://localhost:$port/api/v1/pipelines"),
                token = token,
                body = mapOf("name" to "  ", "script" to "pipeline {}"),
            )
        assertEquals(400, res.statusCode())
    }

    private fun loginAsAdmin(): String {
        val secretFile =
            tempHome
                .resolve(AdminAccountInitializer.SECRETS_DIR)
                .resolve(AdminAccountInitializer.ADMIN_SECRET_FILE)
        val password = Files.readString(secretFile).trim()
        val res =
            sendJson(
                method = "POST",
                uri = URI.create("http://localhost:$port/api/v1/auth/login"),
                token = null,
                body = mapOf("username" to "admin", "password" to password),
            )
        assertEquals(200, res.statusCode())
        return objectMapper.readTree(res.body())["data"]["token"].asString()
    }

    private fun sendGet(
        uri: URI,
        token: String,
    ): HttpResponse<String> =
        client.send(
            HttpRequest
                .newBuilder(uri)
                .header("Authorization", "Bearer $token")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun sendJson(
        method: String,
        uri: URI,
        token: String?,
        body: Any,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
        if (token != null) {
            builder.header("Authorization", "Bearer $token")
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    companion object {
        @TempDir
        @JvmStatic
        lateinit var tempHome: Path

        @DynamicPropertySource
        @JvmStatic
        fun registerHome(registry: DynamicPropertyRegistry) {
            registry.add(AppContextConfiguration.HOME_ENV) { tempHome.toString() }
        }
    }
}
