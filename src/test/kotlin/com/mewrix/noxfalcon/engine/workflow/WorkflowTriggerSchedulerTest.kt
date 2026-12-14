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
class WorkflowTriggerSchedulerTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var workflowTriggerEngine: WorkflowTriggerEngine

    private val client = HttpClient.newHttpClient()

    @Test
    fun `scheduled trigger automatically fires workflow runs and stops after deletion`() {
        val adminToken = loginAsAdmin()
        val workflowsUri = URI.create("http://localhost:$port/api/v1/workflows")

        val createRes =
            sendJson(
                method = "POST",
                uri = workflowsUri,
                payload =
                    mapOf(
                        "name" to "every-second-schedule",
                        "nodes" to
                            listOf(
                                mapOf(
                                    "id" to "sched-1",
                                    "type" to WorkflowNodeTypes.TRIGGER_SCHEDULE,
                                    "label" to "每秒触发",
                                    "config" to mapOf("cron" to "* * * * * *", "timezone" to "UTC"),
                                ),
                            ),
                        "edges" to emptyList<Any>(),
                    ),
                token = adminToken,
            )
        assertEquals(201, createRes.statusCode(), "body=${createRes.body()}")
        val workflowId = objectMapper.readTree(createRes.body())["data"]["id"].asString()
        assertEquals(1, workflowTriggerEngine.activeScheduleCount(workflowId))

        val runsUri = URI.create("http://localhost:$port/api/v1/workflows/$workflowId/runs")
        val deadline = System.currentTimeMillis() + 5_000L
        var runCount = 0
        while (System.currentTimeMillis() < deadline) {
            val listRes =
                client.send(
                    HttpRequest
                        .newBuilder(runsUri)
                        .header("Authorization", "Bearer $adminToken")
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            assertEquals(200, listRes.statusCode())
            val runs = objectMapper.readTree(listRes.body())["data"]
            if (runs.size() > 0 && runs[0]["status"].asString() == WorkflowRunStatus.SUCCEEDED.name) {
                runCount = runs.size()
                break
            }
            Thread.sleep(150L)
        }
        assertTrue(runCount >= 1, "Expected scheduled trigger to create at least one SUCCEEDED run")

        // 停用工作流后应立即注销定时触发器，重新启用后恢复注册
        val pauseRes =
            sendJson(
                method = "PATCH",
                uri = URI.create("http://localhost:$port/api/v1/workflows/$workflowId/active"),
                payload = mapOf("active" to false),
                token = adminToken,
            )
        assertEquals(200, pauseRes.statusCode())
        assertEquals(0, workflowTriggerEngine.activeScheduleCount(workflowId))

        val resumeRes =
            sendJson(
                method = "PATCH",
                uri = URI.create("http://localhost:$port/api/v1/workflows/$workflowId/active"),
                payload = mapOf("active" to true),
                token = adminToken,
            )
        assertEquals(200, resumeRes.statusCode())
        assertEquals(1, workflowTriggerEngine.activeScheduleCount(workflowId))

        val deleteRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/workflows/$workflowId"))
                    .header("Authorization", "Bearer $adminToken")
                    .DELETE()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, deleteRes.statusCode())
        assertEquals(0, workflowTriggerEngine.activeScheduleCount(workflowId))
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
