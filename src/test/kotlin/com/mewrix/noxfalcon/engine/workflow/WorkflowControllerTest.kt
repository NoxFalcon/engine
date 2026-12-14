package com.mewrix.noxfalcon.engine.workflow

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.account.AdminAccountInitializer
import org.junit.jupiter.api.Assertions.assertEquals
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
class WorkflowControllerTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    private val client = HttpClient.newHttpClient()

    @Test
    fun `supports authenticated workflow crud and rejects invalid graphs`() {
        val baseUri = URI.create("http://localhost:$port/api/v1/workflows")

        // 未鉴权请求返回 401
        val unauthRes = client.send(HttpRequest.newBuilder(baseUri).GET().build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(401, unauthRes.statusCode())

        val adminToken = loginAsAdmin()

        // 悬空连线（引用不存在节点）返回 400
        val badGraphRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "bad-flow",
                        "nodes" to
                            listOf(
                                mapOf("id" to "n1", "type" to "trigger.manual", "label" to "Start"),
                            ),
                        "edges" to
                            listOf(
                                mapOf("id" to "e1", "source" to "n1", "target" to "missing"),
                            ),
                    ),
                token = adminToken,
            )
        assertEquals(400, badGraphRes.statusCode())
        assertTrue(badGraphRes.body().contains("INVALID_WORKFLOW_REQUEST"), "body=${badGraphRes.body()}")

        // 创建工作流返回 201 Created
        val createRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "deploy-check",
                        "description" to "run health script",
                        "nodes" to
                            listOf(
                                mapOf(
                                    "id" to "n1",
                                    "type" to "trigger.manual",
                                    "label" to "Manual",
                                    "position" to mapOf("x" to 100.0, "y" to 100.0),
                                ),
                                mapOf(
                                    "id" to "n2",
                                    "type" to "device.shell",
                                    "label" to "Uptime",
                                    "position" to mapOf("x" to 320.0, "y" to 100.0),
                                    "config" to mapOf("deviceId" to "dev-1", "script" to "uptime"),
                                ),
                            ),
                        "edges" to
                            listOf(
                                mapOf("id" to "e1", "source" to "n1", "target" to "n2"),
                            ),
                    ),
                token = adminToken,
            )
        assertEquals(201, createRes.statusCode())
        val createdData = objectMapper.readTree(createRes.body())["data"]
        val workflowId = createdData["id"].asString()
        assertEquals("deploy-check", createdData["name"].asString())
        assertEquals(2, createdData["nodes"].size())
        assertEquals(1, createdData["nodes"][0]["typeVersion"].asInt())
        assertEquals(false, createdData["nodes"][0]["disabled"].asBoolean())
        assertEquals(1, createdData["edges"].size())

        // 查询列表与详情
        val listRes =
            client.send(
                HttpRequest
                    .newBuilder(baseUri)
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, listRes.statusCode())
        val listData = objectMapper.readTree(listRes.body())["data"]
        assertEquals(1, listData.size())
        assertEquals(true, listData[0]["active"].asBoolean())
        assertEquals(2, listData[0]["nodeCount"].asInt())
        assertEquals("trigger.manual", listData[0]["triggerTypes"][0].asString())

        // 快捷停用工作流后恢复启用
        val deactivateRes =
            sendJson(
                method = "PATCH",
                uri = URI.create("http://localhost:$port/api/v1/workflows/$workflowId/active"),
                payload = mapOf("active" to false),
                token = adminToken,
            )
        assertEquals(200, deactivateRes.statusCode())
        assertEquals(false, objectMapper.readTree(deactivateRes.body())["data"]["active"].asBoolean())

        val reactivateRes =
            sendJson(
                method = "PATCH",
                uri = URI.create("http://localhost:$port/api/v1/workflows/$workflowId/active"),
                payload = mapOf("active" to true),
                token = adminToken,
            )
        assertEquals(200, reactivateRes.statusCode())
        assertEquals(true, objectMapper.readTree(reactivateRes.body())["data"]["active"].asBoolean())

        val detailUri = URI.create("http://localhost:$port/api/v1/workflows/$workflowId")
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
        assertEquals("deploy-check", objectMapper.readTree(detailRes.body())["data"]["name"].asString())

        // 更新工作流（包含 typeVersion、disabled 与分支端口）
        val updateRes =
            sendJson(
                method = "PUT",
                uri = detailUri,
                payload =
                    mapOf(
                        "name" to "deploy-check-v2",
                        "nodes" to
                            listOf(
                                mapOf(
                                    "id" to "n1",
                                    "type" to "trigger.manual",
                                    "typeVersion" to 2,
                                    "label" to "Start",
                                    "disabled" to true,
                                ),
                                mapOf("id" to "n2", "type" to "device.shell", "label" to "Run"),
                            ),
                        "edges" to
                            listOf(
                                mapOf(
                                    "id" to "e1",
                                    "source" to "n1",
                                    "target" to "n2",
                                    "sourceHandle" to "true",
                                    "targetHandle" to "in",
                                ),
                            ),
                    ),
                token = adminToken,
            )
        assertEquals(200, updateRes.statusCode())
        val updatedData = objectMapper.readTree(updateRes.body())["data"]
        assertEquals("deploy-check-v2", updatedData["name"].asString())
        assertEquals(2, updatedData["nodes"].size())
        assertEquals(2, updatedData["nodes"][0]["typeVersion"].asInt())
        assertEquals(true, updatedData["nodes"][0]["disabled"].asBoolean())
        assertEquals("true", updatedData["edges"][0]["sourceHandle"].asString())
        assertEquals("in", updatedData["edges"][0]["targetHandle"].asString())

        // 删除工作流后再次查询返回 404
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

        val afterDeleteRes =
            client.send(
                HttpRequest
                    .newBuilder(detailUri)
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(404, afterDeleteRes.statusCode())
        assertTrue(afterDeleteRes.body().contains("WORKFLOW_NOT_FOUND"))

        // 不支持的触发器类型返回 400
        val unsupportedTriggerRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "unsupported-trigger",
                        "nodes" to listOf(mapOf("id" to "t1", "type" to "trigger.webhook")),
                        "edges" to emptyList<Any>(),
                    ),
                token = adminToken,
            )
        assertEquals(400, unsupportedTriggerRes.statusCode())
        assertTrue(unsupportedTriggerRes.body().contains("INVALID_WORKFLOW_REQUEST"))

        // 定时触发器缺少或非法 cron 表达式返回 400
        val badCronRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "bad-cron",
                        "nodes" to
                            listOf(
                                mapOf(
                                    "id" to "t1",
                                    "type" to "trigger.schedule",
                                    "config" to mapOf("cron" to "invalid-cron"),
                                ),
                            ),
                        "edges" to emptyList<Any>(),
                    ),
                token = adminToken,
            )
        assertEquals(400, badCronRes.statusCode())
        assertTrue(badCronRes.body().contains("INVALID_WORKFLOW_REQUEST"))

        // 缺少触发器返回 400
        val noTriggerRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "no-trigger",
                        "nodes" to
                            listOf(
                                mapOf(
                                    "id" to "s1",
                                    "type" to "device.shell",
                                    "config" to mapOf("deviceId" to "d1", "script" to "id"),
                                ),
                            ),
                        "edges" to emptyList<Any>(),
                    ),
                token = adminToken,
            )
        assertEquals(400, noTriggerRes.statusCode())
        assertTrue(noTriggerRes.body().contains("INVALID_WORKFLOW_REQUEST"))

        // 触发器存在上游入边返回 400
        val triggerWithIncomingRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "trigger-with-incoming",
                        "nodes" to
                            listOf(
                                mapOf("id" to "t1", "type" to "trigger.manual"),
                                mapOf("id" to "t2", "type" to "trigger.manual"),
                            ),
                        "edges" to listOf(mapOf("id" to "e1", "source" to "t1", "target" to "t2")),
                    ),
                token = adminToken,
            )
        assertEquals(400, triggerWithIncomingRes.statusCode())
        assertTrue(triggerWithIncomingRes.body().contains("INVALID_WORKFLOW_REQUEST"))

        // 多个独立触发器接入同一工作流允许创建（201 Created）
        val multiTriggerRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "multi-trigger-valid",
                        "nodes" to
                            listOf(
                                mapOf("id" to "t1", "type" to "trigger.manual"),
                                mapOf(
                                    "id" to "t2",
                                    "type" to "trigger.schedule",
                                    "disabled" to true,
                                    "config" to mapOf("cron" to "0 */5 * * * *"),
                                ),
                                mapOf(
                                    "id" to "s1",
                                    "type" to "device.shell",
                                    "config" to mapOf("deviceId" to "d1", "script" to "id"),
                                ),
                            ),
                        "edges" to
                            listOf(
                                mapOf("id" to "e1", "source" to "t1", "target" to "s1"),
                                mapOf("id" to "e2", "source" to "t2", "target" to "s1"),
                            ),
                    ),
                token = adminToken,
            )
        assertEquals(201, multiTriggerRes.statusCode())

        // Accept-Language: zh-CN 时响应头强制携带 UTF-8 且中文文案无乱码
        val zhBadRes =
            client.send(
                HttpRequest
                    .newBuilder(baseUri)
                    .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .header("Authorization", "Bearer $adminToken")
                    .header("Accept-Language", "zh-CN")
                    .POST(
                        HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(
                                mapOf("name" to "", "nodes" to emptyList<Any>(), "edges" to emptyList<Any>()),
                            ),
                        ),
                    ).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(400, zhBadRes.statusCode())
        val contentType = zhBadRes.headers().firstValue("Content-Type").orElse("")
        assertTrue(contentType.lowercase().contains("charset=utf-8"), "contentType=$contentType")
        assertTrue(zhBadRes.body().contains("工作流定义参数或节点连线无效"), "body=${zhBadRes.body()}")

        // 节点目录接口返回内置触发器与动作节点 Schema
        val nodeTypesRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/workflows/node-types"))
                    .header("Authorization", "Bearer $adminToken")
                    .header("Accept-Language", "zh-CN")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, nodeTypesRes.statusCode())
        val nodeTypes = objectMapper.readTree(nodeTypesRes.body())["data"]
        assertEquals(4, nodeTypes.size())
        assertEquals("trigger.manual", nodeTypes[0]["type"].asString())
        assertEquals("TRIGGER", nodeTypes[0]["kind"].asString())
        assertEquals("trigger.schedule", nodeTypes[1]["type"].asString())
        assertEquals("device.shell", nodeTypes[2]["type"].asString())
        assertEquals("ACTION", nodeTypes[2]["kind"].asString())
        assertEquals("设备 Shell 执行", nodeTypes[2]["displayName"].asString())
        assertEquals("logic.if", nodeTypes[3]["type"].asString())
        assertEquals("true", nodeTypes[3]["outputs"][0].asString())
        assertEquals("false", nodeTypes[3]["outputs"][1].asString())

        // 存在未连接到触发器的独立执行节点返回 400
        val orphanActionRes =
            sendJson(
                method = "POST",
                uri = baseUri,
                payload =
                    mapOf(
                        "name" to "orphan-action",
                        "nodes" to
                            listOf(
                                mapOf("id" to "t1", "type" to "trigger.manual"),
                                mapOf(
                                    "id" to "s1",
                                    "type" to "device.shell",
                                    "config" to mapOf("deviceId" to "d1", "script" to "id"),
                                ),
                            ),
                        "edges" to emptyList<Any>(),
                    ),
                token = adminToken,
            )
        assertEquals(400, orphanActionRes.statusCode())
        assertTrue(orphanActionRes.body().contains("INVALID_WORKFLOW_REQUEST"))
    }

    private fun loginAsAdmin(): String {
        val secretFile =
            tempHomeDir
                .resolve(AdminAccountInitializer.SECRETS_DIR)
                .resolve(AdminAccountInitializer.ADMIN_SECRET_FILE)
        val password = Files.readString(secretFile).trim()
        val res =
            sendJson(
                method = "POST",
                uri = URI.create("http://localhost:$port/api/v1/auth/login"),
                payload = mapOf("username" to "admin", "password" to password),
            )
        assertEquals(200, res.statusCode())
        return objectMapper.readTree(res.body())["data"]["token"].asString()
    }

    private fun sendJson(
        method: String,
        uri: URI,
        payload: Any,
        token: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
        if (token != null) {
            builder.header("Authorization", "Bearer $token")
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
