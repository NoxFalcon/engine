package com.mewrix.noxfalcon.engine.workflow

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.account.AdminAccountInitializer
import com.mewrix.noxfalcon.engine.device.DeviceRegistry
import com.mewrix.noxfalcon.engine.device.DeviceTaskDispatcher
import com.mewrix.noxfalcon.engine.device.DeviceTaskMapper
import com.mewrix.noxfalcon.engine.device.DeviceTaskStatus
import com.mewrix.noxfalcon.engine.device.TalonRequestVerifier
import com.mewrix.noxfalcon.engine.device.TalonWebSocketHandler
import com.mewrix.noxfalcon.protocol.talon.v1.ShellOutputStream
import com.mewrix.noxfalcon.protocol.talon.v1.TalonFrame
import com.mewrix.noxfalcon.protocol.talon.v1.executeShellOutputChunk
import com.mewrix.noxfalcon.protocol.talon.v1.executeShellResult
import com.mewrix.noxfalcon.protocol.talon.v1.talonFrame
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
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WorkflowRunnerTest {
    @LocalServerPort
    var port: Int = 0

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var deviceRegistry: DeviceRegistry

    @Autowired
    lateinit var talonRequestVerifier: TalonRequestVerifier

    @Autowired
    lateinit var talonWebSocketHandler: TalonWebSocketHandler

    @Autowired
    lateinit var workflowMapper: WorkflowMapper

    @Autowired
    lateinit var workflowRunMapper: WorkflowRunMapper

    @Autowired
    lateinit var workflowRunner: WorkflowRunner

    @Autowired
    lateinit var deviceTaskMapper: DeviceTaskMapper

    @Autowired
    lateinit var deviceTaskDispatcher: DeviceTaskDispatcher

    private val client = HttpClient.newHttpClient()

    @Test
    fun `executes dag workflow across manual trigger and online talon shell node`() {
        val adminToken = loginAsAdmin()

        // 注册并连接一台在线 talon 设备
        val signPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val encPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val deviceKey = Base64.getUrlEncoder().withoutPadding().encodeToString(signPair.public.encoded)
        val encKey = Base64.getUrlEncoder().withoutPadding().encodeToString(encPair.public.encoded)
        deviceRegistry.registerIfAbsent(deviceKey, encKey, "runner-node-1")

        val wsUri = URI.create("ws://localhost:$port${TalonWebSocketHandler.WS_PATH}")
        val timestamp = Instant.now().epochSecond.toString()
        val wsPayload =
            talonRequestVerifier.buildSigningPayload("GET", TalonWebSocketHandler.WS_PATH, timestamp, ByteArray(0))
        val signature =
            Signature
                .getInstance("Ed25519")
                .apply {
                    initSign(signPair.private)
                    update(wsPayload)
                }.sign()
        val shellRequests = LinkedBlockingQueue<ByteArray>()
        val binaryBuffer = ByteArrayOutputStream()
        val ws =
            client
                .newWebSocketBuilder()
                .header(TalonRequestVerifier.TIMESTAMP_HEADER, timestamp)
                .header(TalonRequestVerifier.PUBLIC_KEY_HEADER, deviceKey)
                .header(
                    TalonRequestVerifier.SIGNATURE_HEADER,
                    Base64.getUrlEncoder().withoutPadding().encodeToString(signature),
                ).buildAsync(
                    wsUri,
                    object : WebSocket.Listener {
                        override fun onBinary(
                            webSocket: WebSocket,
                            data: ByteBuffer,
                            last: Boolean,
                        ): CompletionStage<*>? {
                            val bytes = ByteArray(data.remaining())
                            data.get(bytes)
                            binaryBuffer.writeBytes(bytes)
                            if (last) {
                                shellRequests.offer(binaryBuffer.toByteArray())
                                binaryBuffer.reset()
                            }
                            return super.onBinary(webSocket, data, last)
                        }
                    },
                ).join()

        val connectDeadline = System.currentTimeMillis() + 2000
        while (!talonWebSocketHandler.isOnline(deviceKey) && System.currentTimeMillis() < connectDeadline) {
            Thread.sleep(20)
        }
        assertTrue(talonWebSocketHandler.isOnline(deviceKey))

        // 含环工作流触发时返回 400 WORKFLOW_CYCLE_DETECTED
        val workflowsUri = URI.create("http://localhost:$port/api/v1/workflows")
        val cyclicCreateRes =
            postJson(
                workflowsUri,
                mapOf(
                    "name" to "cyclic-flow",
                    "nodes" to
                        listOf(
                            mapOf("id" to "t1", "type" to "trigger.manual"),
                            mapOf("id" to "a", "type" to "device.shell"),
                            mapOf("id" to "b", "type" to "device.shell"),
                        ),
                    "edges" to
                        listOf(
                            mapOf("id" to "e0", "source" to "t1", "target" to "a"),
                            mapOf("id" to "e1", "source" to "a", "target" to "b"),
                            mapOf("id" to "e2", "source" to "b", "target" to "a"),
                        ),
                ),
                adminToken,
            )
        assertEquals(201, cyclicCreateRes.statusCode())
        val cyclicId = objectMapper.readTree(cyclicCreateRes.body())["data"]["id"].asString()
        val cyclicRunRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$cyclicId/runs"),
                emptyMap<String, Any>(),
                adminToken,
            )
        assertEquals(400, cyclicRunRes.statusCode())
        assertTrue(cyclicRunRes.body().contains("WORKFLOW_CYCLE_DETECTED"))

        // 创建 trigger.manual -> device.shell 工作流并触发运行
        val createRes =
            postJson(
                workflowsUri,
                mapOf(
                    "name" to "shell-dag",
                    "nodes" to
                        listOf(
                            mapOf("id" to "n1", "type" to "trigger.manual", "label" to "Trigger"),
                            mapOf(
                                "id" to "n2",
                                "type" to "device.shell",
                                "label" to "Echo",
                                "config" to mapOf("deviceId" to deviceKey, "script" to "echo workflow-ok"),
                            ),
                        ),
                    "edges" to
                        listOf(
                            mapOf("id" to "e1", "source" to "n1", "target" to "n2"),
                        ),
                ),
                adminToken,
            )
        assertEquals(201, createRes.statusCode())
        val workflowId = objectMapper.readTree(createRes.body())["data"]["id"].asString()

        // 订阅工作流 SSE 事件流，验证运行启动、节点推进与终态完成事件实时推送
        val sseConnected = CompletableFuture<Unit>()
        val sseCompleted = CompletableFuture<List<String>>()
        val sseClient = HttpClient.newHttpClient()
        val sseReq =
            HttpRequest
                .newBuilder(URI.create("http://localhost:$port/api/v1/workflows/$workflowId/events"))
                .header("Authorization", "Bearer $adminToken")
                .GET()
                .build()
        sseClient
            .sendAsync(sseReq, HttpResponse.BodyHandlers.ofLines())
            .thenAccept { sseRes ->
                assertEquals(200, sseRes.statusCode())
                val events = ArrayList<String>()
                val iterator = sseRes.body().iterator()
                while (iterator.hasNext()) {
                    val line = iterator.next()
                    events.add(line)
                    if (line.contains("event:connected")) {
                        sseConnected.complete(Unit)
                    }
                    if (line.contains("event:run.completed")) {
                        sseCompleted.complete(events)
                        break
                    }
                }
            }
        sseConnected.get(3, TimeUnit.SECONDS)

        val runRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$workflowId/runs"),
                emptyMap<String, Any>(),
                adminToken,
            )
        assertEquals(201, runRes.statusCode())
        val runData = objectMapper.readTree(runRes.body())["data"]
        val runId = runData["runId"].asString()
        assertEquals("RUNNING", runData["status"].asString())

        // talon 收到 Shell 执行指令并回传结果，驱动工作流收敛为 SUCCEEDED
        val dispatchedFrame = TalonFrame.parseFrom(requireNotNull(shellRequests.poll(3, TimeUnit.SECONDS)))
        assertTrue(dispatchedFrame.hasExecuteShellRequest())
        val taskId = dispatchedFrame.executeShellRequest.taskId
        assertEquals("echo workflow-ok", dispatchedFrame.executeShellRequest.script)

        val chunkFrame =
            talonFrame {
                protocolVersion = 1
                id = "$taskId-chunk-1"
                this.timestamp = Instant.now().epochSecond
                executeShellOutputChunk =
                    executeShellOutputChunk {
                        this.taskId = taskId
                        stream = ShellOutputStream.SHELL_OUTPUT_STREAM_STDOUT
                        data = "hello-stream\n"
                        seq = 1
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(chunkFrame.toByteArray()), true).join()

        val resultFrame =
            talonFrame {
                protocolVersion = 1
                id = taskId
                this.timestamp = Instant.now().epochSecond
                executeShellResult =
                    executeShellResult {
                        this.taskId = taskId
                        exitCode = 0
                        stdout = "workflow-ok\n"
                        stderr = ""
                        error = ""
                        finishedAt = Instant.now().epochSecond
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(resultFrame.toByteArray()), true).join()

        val detailUri = URI.create("http://localhost:$port/api/v1/workflows/$workflowId/runs/$runId")
        val deadline = System.currentTimeMillis() + 3000
        var finalBody = ""
        while (System.currentTimeMillis() < deadline) {
            val res =
                client.send(
                    HttpRequest
                        .newBuilder(detailUri)
                        .header("Authorization", "Bearer $adminToken")
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            assertEquals(200, res.statusCode())
            finalBody = res.body()
            if (objectMapper.readTree(finalBody)["data"]["status"].asString() == "SUCCEEDED") {
                break
            }
            Thread.sleep(20)
        }

        val finalData = objectMapper.readTree(finalBody)["data"]
        assertEquals("SUCCEEDED", finalData["status"].asString())
        val shellNode = finalData["nodes"].first { it["nodeId"].asString() == "n2" }
        assertEquals("SUCCEEDED", shellNode["status"].asString())
        assertEquals("workflow-ok\n", shellNode["output"]["stdout"].asString())

        val sseLines = sseCompleted.get(3, TimeUnit.SECONDS)
        val sseText = sseLines.joinToString("\n")
        assertTrue(sseText.contains("event:run.started"), "sse=$sseText")
        assertTrue(sseText.contains("event:node.updated"), "sse=$sseText")
        assertTrue(sseText.contains("event:node.output"), "sse=$sseText")
        assertTrue(sseText.contains("hello-stream"), "sse=$sseText")
        assertTrue(sseText.contains("event:run.completed"), "sse=$sseText")

        // 按状态与 limit 查询运行历史
        val filteredRunsRes =
            client.send(
                HttpRequest
                    .newBuilder(
                        URI.create("http://localhost:$port/api/v1/workflows/$workflowId/runs?status=SUCCEEDED&limit=1"),
                    ).header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, filteredRunsRes.statusCode())
        val filteredRuns = objectMapper.readTree(filteredRunsRes.body())["data"]
        assertEquals(1, filteredRuns.size())
        assertEquals("SUCCEEDED", filteredRuns[0]["status"].asString())

        // 多触发器工作流指定 triggerNodeId 启动时仅激活对应触发器节点
        val dualCreateRes =
            postJson(
                workflowsUri,
                mapOf(
                    "name" to "dual-trigger-flow",
                    "nodes" to
                        listOf(
                            mapOf("id" to "t1", "type" to "trigger.manual", "label" to "M1"),
                            mapOf("id" to "t2", "type" to "trigger.manual", "label" to "M2"),
                        ),
                    "edges" to emptyList<Any>(),
                ),
                adminToken,
            )
        assertEquals(201, dualCreateRes.statusCode())
        val dualId = objectMapper.readTree(dualCreateRes.body())["data"]["id"].asString()
        val dualRunRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$dualId/runs"),
                mapOf("triggerNodeId" to "t2"),
                adminToken,
            )
        assertEquals(201, dualRunRes.statusCode())
        val dualNodes = objectMapper.readTree(dualRunRes.body())["data"]["nodes"]
        assertEquals("SKIPPED", dualNodes.first { it["nodeId"].asString() == "t1" }["status"].asString())
        assertEquals("SUCCEEDED", dualNodes.first { it["nodeId"].asString() == "t2" }["status"].asString())

        // 三节点串联测试：下游 device.shell 引用 {{ $input.stdout }} 与 {{ $nodes.s1.exitCode }}
        val chainCreateRes =
            postJson(
                workflowsUri,
                mapOf(
                    "name" to "chain-expression-flow",
                    "nodes" to
                        listOf(
                            mapOf("id" to "t1", "type" to "trigger.manual", "label" to "Start"),
                            mapOf(
                                "id" to "s1",
                                "type" to "device.shell",
                                "config" to mapOf("deviceId" to deviceKey, "script" to "echo upstream"),
                            ),
                            mapOf(
                                "id" to "s2",
                                "type" to "device.shell",
                                "config" to
                                    mapOf(
                                        "deviceId" to deviceKey,
                                        "script" to "echo got={{ \$input.stdout }}|code={{ \$nodes.s1.exitCode }}",
                                    ),
                            ),
                        ),
                    "edges" to
                        listOf(
                            mapOf("id" to "e1", "source" to "t1", "target" to "s1"),
                            mapOf("id" to "e2", "source" to "s1", "target" to "s2"),
                        ),
                ),
                adminToken,
            )
        assertEquals(201, chainCreateRes.statusCode())
        val chainId = objectMapper.readTree(chainCreateRes.body())["data"]["id"].asString()
        val chainRunRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$chainId/runs"),
                emptyMap<String, Any>(),
                adminToken,
            )
        assertEquals(201, chainRunRes.statusCode())

        val s1Frame = TalonFrame.parseFrom(requireNotNull(shellRequests.poll(3, TimeUnit.SECONDS)))
        assertEquals("echo upstream", s1Frame.executeShellRequest.script)
        val s1TaskId = s1Frame.executeShellRequest.taskId
        ws
            .sendBinary(
                ByteBuffer.wrap(
                    talonFrame {
                        protocolVersion = 1
                        id = s1TaskId
                        this.timestamp = Instant.now().epochSecond
                        executeShellResult =
                            executeShellResult {
                                this.taskId = s1TaskId
                                exitCode = 0
                                stdout = "upstream-val\r\n"
                                stderr = ""
                                error = ""
                                finishedAt = Instant.now().epochSecond
                            }
                    }.toByteArray(),
                ),
                true,
            ).join()

        val s2Frame = TalonFrame.parseFrom(requireNotNull(shellRequests.poll(3, TimeUnit.SECONDS)))
        assertEquals("echo got=upstream-val|code=0", s2Frame.executeShellRequest.script)
        val s2TaskId = s2Frame.executeShellRequest.taskId
        ws
            .sendBinary(
                ByteBuffer.wrap(
                    talonFrame {
                        protocolVersion = 1
                        id = s2TaskId
                        this.timestamp = Instant.now().epochSecond
                        executeShellResult =
                            executeShellResult {
                                this.taskId = s2TaskId
                                exitCode = 0
                                stdout = "got=upstream-val|code=0\n"
                                stderr = ""
                                error = ""
                                finishedAt = Instant.now().epochSecond
                            }
                    }.toByteArray(),
                ),
                true,
            ).join()

        val chainRunId = objectMapper.readTree(chainRunRes.body())["data"]["runId"].asString()
        val chainDetailUri = URI.create("http://localhost:$port/api/v1/workflows/$chainId/runs/$chainRunId")
        val chainDeadline = System.currentTimeMillis() + 3000
        var chainStatus = ""
        while (System.currentTimeMillis() < chainDeadline) {
            val res =
                client.send(
                    HttpRequest
                        .newBuilder(chainDetailUri)
                        .header("Authorization", "Bearer $adminToken")
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            chainStatus = objectMapper.readTree(res.body())["data"]["status"].asString()
            if (chainStatus == "SUCCEEDED") {
                break
            }
            Thread.sleep(20)
        }
        assertEquals("SUCCEEDED", chainStatus)

        // 条件分支测试：t1 -> s1 -> ifNode -> (true: branchTrue, false: branchFalse)
        val ifCreateRes =
            postJson(
                workflowsUri,
                mapOf(
                    "name" to "if-branch-flow",
                    "nodes" to
                        listOf(
                            mapOf("id" to "t1", "type" to "trigger.manual", "label" to "Start"),
                            mapOf(
                                "id" to "s1",
                                "type" to "device.shell",
                                "config" to mapOf("deviceId" to deviceKey, "script" to "echo ok"),
                            ),
                            mapOf(
                                "id" to "if1",
                                "type" to "logic.if",
                                "config" to
                                    mapOf(
                                        "left" to "{{ \$input.stdout }}",
                                        "operator" to "contains",
                                        "right" to "MATCH_ME",
                                    ),
                            ),
                            mapOf(
                                "id" to "bTrue",
                                "type" to "device.shell",
                                "config" to mapOf("deviceId" to deviceKey, "script" to "echo true-branch"),
                            ),
                            mapOf(
                                "id" to "bFalse",
                                "type" to "device.shell",
                                "config" to mapOf("deviceId" to deviceKey, "script" to "echo false-branch"),
                            ),
                        ),
                    "edges" to
                        listOf(
                            mapOf("id" to "e1", "source" to "t1", "target" to "s1"),
                            mapOf("id" to "e2", "source" to "s1", "target" to "if1"),
                            mapOf("id" to "e3", "source" to "if1", "target" to "bTrue", "sourceHandle" to "true"),
                            mapOf("id" to "e4", "source" to "if1", "target" to "bFalse", "sourceHandle" to "false"),
                        ),
                ),
                adminToken,
            )
        assertEquals(201, ifCreateRes.statusCode())
        val ifFlowId = objectMapper.readTree(ifCreateRes.body())["data"]["id"].asString()
        val ifRunRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$ifFlowId/runs"),
                emptyMap<String, Any>(),
                adminToken,
            )
        assertEquals(201, ifRunRes.statusCode())
        val ifRunId = objectMapper.readTree(ifRunRes.body())["data"]["runId"].asString()

        val ifS1Frame = TalonFrame.parseFrom(requireNotNull(shellRequests.poll(3, TimeUnit.SECONDS)))
        val ifS1TaskId = ifS1Frame.executeShellRequest.taskId
        ws
            .sendBinary(
                ByteBuffer.wrap(
                    talonFrame {
                        protocolVersion = 1
                        id = ifS1TaskId
                        this.timestamp = Instant.now().epochSecond
                        executeShellResult =
                            executeShellResult {
                                this.taskId = ifS1TaskId
                                exitCode = 0
                                stdout = "hello MATCH_ME world\n"
                                stderr = ""
                                error = ""
                                finishedAt = Instant.now().epochSecond
                            }
                    }.toByteArray(),
                ),
                true,
            ).join()

        val bTrueFrame = TalonFrame.parseFrom(requireNotNull(shellRequests.poll(3, TimeUnit.SECONDS)))
        assertEquals("echo true-branch", bTrueFrame.executeShellRequest.script)
        val bTrueTaskId = bTrueFrame.executeShellRequest.taskId
        ws
            .sendBinary(
                ByteBuffer.wrap(
                    talonFrame {
                        protocolVersion = 1
                        id = bTrueTaskId
                        this.timestamp = Instant.now().epochSecond
                        executeShellResult =
                            executeShellResult {
                                this.taskId = bTrueTaskId
                                exitCode = 0
                                stdout = "true-branch\n"
                                stderr = ""
                                error = ""
                                finishedAt = Instant.now().epochSecond
                            }
                    }.toByteArray(),
                ),
                true,
            ).join()

        val ifDetailUri = URI.create("http://localhost:$port/api/v1/workflows/$ifFlowId/runs/$ifRunId")
        val ifDeadline = System.currentTimeMillis() + 3000
        var ifFinalBody = ""
        while (System.currentTimeMillis() < ifDeadline) {
            val res =
                client.send(
                    HttpRequest
                        .newBuilder(ifDetailUri)
                        .header("Authorization", "Bearer $adminToken")
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            ifFinalBody = res.body()
            if (objectMapper.readTree(ifFinalBody)["data"]["status"].asString() == "SUCCEEDED") {
                break
            }
            Thread.sleep(20)
        }
        val ifFinalNodes = objectMapper.readTree(ifFinalBody)["data"]["nodes"]
        assertEquals("SUCCEEDED", ifFinalNodes.first { it["nodeId"].asString() == "if1" }["status"].asString())
        assertEquals("true", ifFinalNodes.first { it["nodeId"].asString() == "if1" }["output"]["branch"].asString())
        assertEquals("SUCCEEDED", ifFinalNodes.first { it["nodeId"].asString() == "bTrue" }["status"].asString())
        assertEquals("SKIPPED", ifFinalNodes.first { it["nodeId"].asString() == "bFalse" }["status"].asString())

        // 取消运行测试：触发后立即取消，向设备下发 CancelTaskRequest 并收敛为 CANCELLED
        val cancelCreateRes =
            postJson(
                workflowsUri,
                mapOf(
                    "name" to "cancel-flow",
                    "nodes" to
                        listOf(
                            mapOf("id" to "t1", "type" to "trigger.manual", "label" to "Start"),
                            mapOf(
                                "id" to "s1",
                                "type" to "device.shell",
                                "config" to mapOf("deviceId" to deviceKey, "script" to "sleep 30"),
                            ),
                        ),
                    "edges" to listOf(mapOf("id" to "e1", "source" to "t1", "target" to "s1")),
                ),
                adminToken,
            )
        assertEquals(201, cancelCreateRes.statusCode())
        val cancelFlowId = objectMapper.readTree(cancelCreateRes.body())["data"]["id"].asString()
        val cancelStartRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$cancelFlowId/runs"),
                emptyMap<String, Any>(),
                adminToken,
            )
        assertEquals(201, cancelStartRes.statusCode())
        val cancelRunId = objectMapper.readTree(cancelStartRes.body())["data"]["runId"].asString()
        val execReqFrame = TalonFrame.parseFrom(requireNotNull(shellRequests.poll(3, TimeUnit.SECONDS)))
        assertTrue(execReqFrame.hasExecuteShellRequest())

        val cancelRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$cancelFlowId/runs/$cancelRunId/cancel"),
                emptyMap<String, Any>(),
                adminToken,
            )
        assertEquals(200, cancelRes.statusCode())
        val cancelData = objectMapper.readTree(cancelRes.body())["data"]
        assertEquals("CANCELLED", cancelData["status"].asString())
        assertEquals("trigger.manual", cancelData["triggerType"].asString())
        assertEquals("Start", cancelData["nodes"].first { it["nodeId"].asString() == "t1" }["nodeLabel"].asString())
        assertEquals("CANCELLED", cancelData["nodes"].first { it["nodeId"].asString() == "s1" }["status"].asString())

        val cancelWsFrame = TalonFrame.parseFrom(requireNotNull(shellRequests.poll(3, TimeUnit.SECONDS)))
        assertTrue(cancelWsFrame.hasCancelTaskRequest())
        assertEquals(execReqFrame.executeShellRequest.taskId, cancelWsFrame.cancelTaskRequest.taskId)

        // 全局运行历史接口支持按状态过滤并附带 workflowName
        val globalCancelledRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/workflows/runs?status=CANCELLED&limit=10"))
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, globalCancelledRes.statusCode())
        val globalRuns = objectMapper.readTree(globalCancelledRes.body())["data"]
        assertTrue(globalRuns.size() >= 1)
        assertEquals("cancel-flow", globalRuns[0]["workflowName"].asString())
        assertEquals("CANCELLED", globalRuns[0]["status"].asString())

        // 工作流列表摘要附带 recentRuns 供近期构建条形图展示
        val workflowsRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/workflows"))
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, workflowsRes.statusCode())
        val cancelFlowSummary =
            objectMapper.readTree(workflowsRes.body())["data"].first {
                it["id"].asString() == cancelFlowId
            }
        assertEquals("CANCELLED", cancelFlowSummary["recentRuns"][0]["status"].asString())
        assertEquals(cancelRunId, cancelFlowSummary["recentRuns"][0]["runId"].asString())
        assertEquals(1, cancelFlowSummary["recentRuns"][0]["runNumber"].asInt())
        assertEquals("#1", cancelFlowSummary["recentRuns"][0]["runName"].asString())

        // 支持触发时自定义单次运行名称
        val namedRunRes =
            postJson(
                URI.create("http://localhost:$port/api/v1/workflows/$cancelFlowId/runs"),
                mapOf("runName" to "Release v1.0"),
                adminToken,
            )
        assertEquals(201, namedRunRes.statusCode())
        val namedRunData = objectMapper.readTree(namedRunRes.body())["data"]
        assertEquals(2, namedRunData["runNumber"].asInt())
        assertEquals("Release v1.0", namedRunData["runName"].asString())

        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join()
    }

    @Test
    fun `recovers leftover incomplete runs and device tasks on startup`() {
        val signPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val encPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val deviceKey = Base64.getUrlEncoder().withoutPadding().encodeToString(signPair.public.encoded)
        val encKey = Base64.getUrlEncoder().withoutPadding().encodeToString(encPair.public.encoded)
        deviceRegistry.registerIfAbsent(deviceKey, encKey, "recovery-node")

        val now = Instant.now().epochSecond
        val taskId = UUID.randomUUID().toString()
        deviceTaskMapper.insert(
            taskId = taskId,
            devicePublicKey = deviceKey,
            action = DeviceTaskDispatcher.ACTION_SHELL,
            script = "sleep 10",
            timeoutSeconds = 30,
            status = DeviceTaskStatus.DISPATCHED.name,
            createdAt = now,
        )

        val workflowId = UUID.randomUUID().toString()
        workflowMapper.insert(
            id = workflowId,
            name = "recovery-flow",
            description = null,
            nodesJson = "[]",
            edgesJson = "[]",
            active = true,
            createdAt = now,
            updatedAt = now,
        )
        val runId = UUID.randomUUID().toString()
        workflowRunMapper.insertRun(
            runId = runId,
            workflowId = workflowId,
            runNumber = 1,
            runName = "#1",
            status = WorkflowRunStatus.RUNNING.name,
            startedAt = now,
        )
        workflowRunMapper.insertNodeRun(
            runId = runId,
            nodeId = "n-running",
            nodeType = WorkflowNodeTypes.DEVICE_SHELL,
            status = WorkflowNodeStatus.RUNNING.name,
        )
        workflowRunMapper.insertNodeRun(
            runId = runId,
            nodeId = "n-pending",
            nodeType = WorkflowNodeTypes.DEVICE_SHELL,
            status = WorkflowNodeStatus.PENDING.name,
        )

        assertTrue(deviceTaskDispatcher.recoverIncompleteTasks() >= 1)
        assertTrue(workflowRunner.recoverIncompleteRuns() >= 1)

        val recoveredTask = deviceTaskMapper.findByTaskId(taskId)
        assertNotNull(recoveredTask)
        assertEquals(DeviceTaskStatus.FAILED.name, recoveredTask?.status)
        assertNotNull(recoveredTask?.finishedAt)
        assertEquals(DeviceTaskDispatcher.STARTUP_RECOVERY_ERROR, recoveredTask?.error)

        val recoveredRun = workflowRunMapper.findRunById(runId)
        assertNotNull(recoveredRun)
        assertEquals(WorkflowRunStatus.FAILED.name, recoveredRun?.status)
        assertNotNull(recoveredRun?.finishedAt)

        val nodeRuns = workflowRunMapper.listNodeRuns(runId).associateBy { it.nodeId }
        assertEquals(WorkflowNodeStatus.FAILED.name, nodeRuns["n-running"]?.status)
        assertNotNull(nodeRuns["n-running"]?.finishedAt)
        assertEquals(WorkflowNodeStatus.SKIPPED.name, nodeRuns["n-pending"]?.status)
        assertNotNull(nodeRuns["n-pending"]?.finishedAt)
    }

    @Test
    fun `expires timed out device task and fails waiting workflow run`() {
        val signPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val encPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val deviceKey = Base64.getUrlEncoder().withoutPadding().encodeToString(signPair.public.encoded)
        val encKey = Base64.getUrlEncoder().withoutPadding().encodeToString(encPair.public.encoded)
        deviceRegistry.registerIfAbsent(deviceKey, encKey, "watchdog-node")

        val now = Instant.now().epochSecond
        val taskId = UUID.randomUUID().toString()
        deviceTaskMapper.insert(
            taskId = taskId,
            devicePublicKey = deviceKey,
            action = DeviceTaskDispatcher.ACTION_SHELL,
            script = "sleep 60",
            timeoutSeconds = 10,
            status = DeviceTaskStatus.DISPATCHED.name,
            createdAt = now - 60,
        )

        val workflowId = UUID.randomUUID().toString()
        val nodesJson =
            objectMapper.writeValueAsString(
                listOf(
                    mapOf("id" to "t1", "type" to "trigger.manual", "label" to "Start"),
                    mapOf(
                        "id" to "s1",
                        "type" to "device.shell",
                        "config" to mapOf("deviceId" to deviceKey, "script" to "sleep 60"),
                    ),
                ),
            )
        val edgesJson =
            objectMapper.writeValueAsString(
                listOf(mapOf("id" to "e1", "source" to "t1", "target" to "s1")),
            )
        workflowMapper.insert(
            id = workflowId,
            name = "watchdog-flow",
            description = null,
            nodesJson = nodesJson,
            edgesJson = edgesJson,
            active = true,
            createdAt = now - 60,
            updatedAt = now - 60,
        )
        val runId = UUID.randomUUID().toString()
        workflowRunMapper.insertRun(
            runId = runId,
            workflowId = workflowId,
            runNumber = 1,
            runName = "#1",
            status = WorkflowRunStatus.RUNNING.name,
            startedAt = now - 60,
        )
        workflowRunMapper.insertNodeRun(
            runId = runId,
            nodeId = "t1",
            nodeType = WorkflowNodeTypes.TRIGGER_MANUAL,
            status = WorkflowNodeStatus.SUCCEEDED.name,
        )
        workflowRunMapper.insertNodeRun(
            runId = runId,
            nodeId = "s1",
            nodeType = WorkflowNodeTypes.DEVICE_SHELL,
            status = WorkflowNodeStatus.PENDING.name,
        )
        workflowRunMapper.markNodeRunning(
            runId = runId,
            nodeId = "s1",
            taskId = taskId,
            startedAt = now - 60,
        )

        assertTrue(deviceTaskDispatcher.expireTimedOutTasks(nowEpochSeconds = now, graceSeconds = 15) >= 1)

        val expiredTask = deviceTaskMapper.findByTaskId(taskId)
        assertNotNull(expiredTask)
        assertEquals(DeviceTaskStatus.FAILED.name, expiredTask?.status)
        assertTrue(expiredTask?.error?.contains("timed out on engine") == true)

        val failedRun = workflowRunMapper.findRunById(runId)
        assertNotNull(failedRun)
        assertEquals(WorkflowRunStatus.FAILED.name, failedRun?.status)
        assertNotNull(failedRun?.finishedAt)

        val nodeRuns = workflowRunMapper.listNodeRuns(runId).associateBy { it.nodeId }
        assertEquals(WorkflowNodeStatus.FAILED.name, nodeRuns["s1"]?.status)
    }

    private fun loginAsAdmin(): String {
        val secretFile =
            tempHomeDir
                .resolve(AdminAccountInitializer.SECRETS_DIR)
                .resolve(AdminAccountInitializer.ADMIN_SECRET_FILE)
        val password = Files.readString(secretFile).trim()
        val res =
            postJson(
                URI.create("http://localhost:$port/api/v1/auth/login"),
                mapOf("username" to "admin", "password" to password),
            )
        assertEquals(200, res.statusCode())
        return objectMapper.readTree(res.body())["data"]["token"].asString()
    }

    private fun postJson(
        uri: URI,
        payload: Any,
        token: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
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
