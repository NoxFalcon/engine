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

        val createScript = "pipeline { name 'deploy-api'; description 'Deploy service' }"
        // 创建
        val createRes =
            sendJson(
                method = "POST",
                uri = URI.create(baseUri),
                token = token,
                body = mapOf("script" to createScript),
            )
        assertEquals(201, createRes.statusCode())
        val createdData = objectMapper.readTree(createRes.body())["data"]
        val id = createdData["id"].asString()
        assertNotNull(id)
        assertEquals("deploy-api", createdData["name"].asString())
        assertEquals("Deploy service", createdData["description"].asString())

        // 列表查询
        val listRes = sendGet(URI.create(baseUri), token)
        assertEquals(200, listRes.statusCode())
        val listData = objectMapper.readTree(listRes.body())["data"]
        assertEquals(1, listData.size())
        assertEquals(id, listData[0]["id"].asString())

        // 详情查询
        val detailRes = sendGet(URI.create("$baseUri/$id"), token)
        assertEquals(200, detailRes.statusCode())
        assertEquals(createScript, objectMapper.readTree(detailRes.body())["data"]["script"].asString())

        // 更新
        val updateRes =
            sendJson(
                method = "PUT",
                uri = URI.create("$baseUri/$id"),
                token = token,
                body =
                    mapOf(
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
        assertEquals(
            listOf(
                "pipeline",
                "name",
                "description",
                "env",
                "agent",
                "name",
                "triggers",
                "manual",
                "cron",
                "tasks",
                "task",
                "sh",
                "env",
                "timeout",
            ),
            labels,
        )
    }

    @Test
    fun `rejects invalid groovy or dsl script on create and update`() {
        val token = loginAsAdmin()
        val baseUri = "http://localhost:$port/api/v1/pipelines"

        // 创建时拒绝缺少 pipeline/name 的脚本、非法 agent 配置与沙箱违规脚本
        for (badScript in listOf(
            "def x = 1",
            "pipeline {}",
            "System.exit(1)",
            "pipeline { name 'p'; agent {} }",
            "pipeline { name 'p'; agent { name '' } }",
        )) {
            val res =
                sendJson(
                    method = "POST",
                    uri = URI.create(baseUri),
                    token = token,
                    body = mapOf("script" to badScript),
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
                                    "script" to "pipeline { name 'p'; agent {} }",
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
                body = mapOf("script" to "pipeline { name 'valid-pipe' }"),
            )
        assertEquals(201, createRes.statusCode())
        val id = objectMapper.readTree(createRes.body())["data"]["id"].asString()

        val updateRes =
            sendJson(
                method = "PUT",
                uri = URI.create("$baseUri/$id"),
                token = token,
                body = mapOf("script" to "def x = 1"),
            )
        assertEquals(400, updateRes.statusCode())
        assertEquals("INVALID_PIPELINE_SCRIPT", objectMapper.readTree(updateRes.body())["code"].asString())
    }

    @Test
    fun `rejects blank script`() {
        val token = loginAsAdmin()
        val res =
            sendJson(
                method = "POST",
                uri = URI.create("http://localhost:$port/api/v1/pipelines"),
                token = token,
                body = mapOf("script" to "  "),
            )
        assertEquals(400, res.statusCode())
    }

    @Test
    fun `triggers manual pipeline run in memory and queries status`() {
        val token = loginAsAdmin()
        val baseUri = "http://localhost:$port/api/v1/pipelines"

        // 未配置 triggers { manual() } 时禁止手动触发
        val noManualCreate =
            sendJson(
                method = "POST",
                uri = URI.create(baseUri),
                token = token,
                body = mapOf("script" to "pipeline { name 'no-manual' }"),
            )
        assertEquals(201, noManualCreate.statusCode())
        val noManualId = objectMapper.readTree(noManualCreate.body())["data"]["id"].asString()

        val blockedTrigger = sendPost(URI.create("$baseUri/$noManualId/runs"), token)
        assertEquals(400, blockedTrigger.statusCode())
        assertEquals("MANUAL_TRIGGER_NOT_ENABLED", objectMapper.readTree(blockedTrigger.body())["code"].asString())

        // 配置了 triggers { manual() } 的流水线可入队并完成执行
        val manualCreate =
            sendJson(
                method = "POST",
                uri = URI.create(baseUri),
                token = token,
                body = mapOf("script" to "pipeline { name 'with-manual'; triggers { manual() } }"),
            )
        assertEquals(201, manualCreate.statusCode())
        val manualId = objectMapper.readTree(manualCreate.body())["data"]["id"].asString()

        val triggerRes = sendPost(URI.create("$baseUri/$manualId/runs"), token)
        assertEquals(201, triggerRes.statusCode())
        val runId = objectMapper.readTree(triggerRes.body())["data"]["runId"].asString()

        val deadline = System.currentTimeMillis() + 3000
        var finalStatus = ""
        while (System.currentTimeMillis() < deadline) {
            val runRes = sendGet(URI.create("$baseUri/runs/$runId"), token)
            assertEquals(200, runRes.statusCode())
            finalStatus = objectMapper.readTree(runRes.body())["data"]["status"].asString()
            if (finalStatus == "SUCCEEDED" || finalStatus == "FAILED") {
                break
            }
            Thread.sleep(20)
        }
        assertEquals("SUCCEEDED", finalStatus)

        val listRunsRes = sendGet(URI.create("$baseUri/$manualId/runs"), token)
        assertEquals(200, listRunsRes.statusCode())
        val runsData = objectMapper.readTree(listRunsRes.body())["data"]
        assertEquals(1, runsData.size())
        assertEquals(runId, runsData[0]["runId"].asString())
        assertEquals("SUCCEEDED", runsData[0]["status"].asString())
        assertEquals(true, runsData[0]["tasks"].isArray)
        assertEquals(0, runsData[0]["tasks"].size())

        assertEquals(404, sendGet(URI.create("$baseUri/runs/missing-run"), token).statusCode())
        assertEquals(404, sendPost(URI.create("$baseUri/runs/missing-run/cancel"), token).statusCode())

        // 排队中运行支持通过接口取消
        val queuedCreate =
            sendJson(
                method = "POST",
                uri = URI.create(baseUri),
                token = token,
                body =
                    mapOf(
                        "script" to
                            "pipeline { name 'queued-cancel'; agent { name 'offline-agent' }; triggers { manual() } }",
                    ),
            )
        assertEquals(201, queuedCreate.statusCode())
        val queuedId = objectMapper.readTree(queuedCreate.body())["data"]["id"].asString()

        val queuedTriggerRes = sendPost(URI.create("$baseUri/$queuedId/runs"), token)
        assertEquals(201, queuedTriggerRes.statusCode())
        val queuedRunId = objectMapper.readTree(queuedTriggerRes.body())["data"]["runId"].asString()

        val cancelRes = sendPost(URI.create("$baseUri/runs/$queuedRunId/cancel"), token)
        assertEquals(200, cancelRes.statusCode())
        assertEquals("CANCELLED", objectMapper.readTree(cancelRes.body())["data"]["status"].asString())

        val globalRunsRes = sendGet(URI.create("$baseUri/runs?limit=10"), token)
        assertEquals(200, globalRunsRes.statusCode())
        val globalRunsData = objectMapper.readTree(globalRunsRes.body())["data"]
        assertEquals(true, globalRunsData.size() >= 2)
        assertEquals(queuedRunId, globalRunsData[0]["runId"].asString())
        assertEquals("queued-cancel", globalRunsData[0]["pipelineName"].asString())
    }

    private fun sendPost(
        uri: URI,
        token: String,
    ): HttpResponse<String> =
        client.send(
            HttpRequest
                .newBuilder(uri)
                .header("Authorization", "Bearer $token")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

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
