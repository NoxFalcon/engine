package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.pipeline.PipelineRunStatus
import com.mewrix.noxfalcon.engine.pipeline.PipelineScheduler
import com.mewrix.noxfalcon.engine.session.SessionManager
import com.mewrix.noxfalcon.protocol.talon.v1.TalonFrame
import com.mewrix.noxfalcon.protocol.talon.v1.executeShellResult
import com.mewrix.noxfalcon.protocol.talon.v1.heartbeat
import com.mewrix.noxfalcon.protocol.talon.v1.prepareWorkspaceResult
import com.mewrix.noxfalcon.protocol.talon.v1.talonFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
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
import java.net.http.WebSocketHandshakeException
import java.nio.ByteBuffer
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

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

    @Autowired
    lateinit var deviceHeartbeatMapper: DeviceHeartbeatMapper

    @Autowired
    lateinit var deviceWorkspaceManager: DeviceWorkspaceManager

    @Autowired
    lateinit var pipelineScheduler: PipelineScheduler

    @Autowired
    lateinit var sessionManager: SessionManager

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var deviceTaskDispatcher: DeviceTaskDispatcher

    @Autowired
    lateinit var deviceTaskMapper: DeviceTaskMapper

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

        val ackFuture = CompletableFuture<ByteArray>()
        val shellRequestFuture = CompletableFuture<ByteArray>()
        val prepareRequestFuture = CompletableFuture<ByteArray>()
        val scheduledPrepareFuture = CompletableFuture<ByteArray>()
        val scheduledShellFuture = CompletableFuture<ByteArray>()
        val binaryBuffer = ByteArrayOutputStream()
        val ws =
            client
                .newWebSocketBuilder()
                .header(TalonRequestVerifier.TIMESTAMP_HEADER, timestamp)
                .header(TalonRequestVerifier.PUBLIC_KEY_HEADER, publicKey)
                .header(TalonRequestVerifier.SIGNATURE_HEADER, signatureB64)
                .buildAsync(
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
                                val frameBytes = binaryBuffer.toByteArray()
                                binaryBuffer.reset()
                                if (!ackFuture.isDone) {
                                    ackFuture.complete(frameBytes)
                                } else if (!shellRequestFuture.isDone) {
                                    shellRequestFuture.complete(frameBytes)
                                } else if (!prepareRequestFuture.isDone) {
                                    prepareRequestFuture.complete(frameBytes)
                                } else if (!scheduledPrepareFuture.isDone) {
                                    scheduledPrepareFuture.complete(frameBytes)
                                } else {
                                    scheduledShellFuture.complete(frameBytes)
                                }
                            }
                            return super.onBinary(webSocket, data, last)
                        }
                    },
                ).join()

        // 等待服务端异步触发 afterConnectionEstablished 并注册在线会话
        val connectDeadline = System.currentTimeMillis() + 2000
        while (!talonWebSocketHandler.isOnline(publicKey) && System.currentTimeMillis() < connectDeadline) {
            Thread.sleep(20)
        }
        assertTrue(talonWebSocketHandler.isOnline(publicKey))

        // 发送 Protobuf 心跳帧，验证服务端回传匹配的 HeartbeatAck
        val heartbeatFrame =
            talonFrame {
                protocolVersion = 1
                id = "hb-1"
                this.timestamp = Instant.now().epochSecond
                heartbeat =
                    heartbeat {
                        os = "linux"
                        arch = "amd64"
                        agentVersion = "0.1.0"
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(heartbeatFrame.toByteArray()), true).join()
        val ackBytes = ackFuture.get(3, TimeUnit.SECONDS)
        val ackFrame = TalonFrame.parseFrom(ackBytes)
        assertEquals(1, ackFrame.protocolVersion)
        assertEquals("hb-1", ackFrame.id)
        assertTrue(ackFrame.hasHeartbeatAck())
        assertTrue(ackFrame.heartbeatAck.serverTime > 0)

        // 验证心跳运行信息已落库到 device_heartbeats
        val recorded = deviceHeartbeatMapper.findByPublicKey(publicKey)
        assertNotNull(recorded)
        assertEquals("linux", recorded?.os)
        assertEquals("amd64", recorded?.arch)
        assertEquals("0.1.0", recorded?.agentVersion)
        assertTrue((recorded?.lastSeenAt ?: 0L) > 0)

        // 验证管理员查询设备详情时返回 online=true 与心跳运行信息
        val adminToken = sessionManager.createSession().token
        val detailRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/devices/$publicKey"))
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, detailRes.statusCode())
        val detailData = objectMapper.readTree(detailRes.body())["data"]
        assertEquals(true, detailData["online"].asBoolean())
        assertEquals("linux", detailData["os"].asString())
        assertEquals("amd64", detailData["arch"].asString())
        assertEquals("0.1.0", detailData["agentVersion"].asString())
        assertTrue(detailData["lastSeenAt"].asLong() > 0)

        // 下发 Shell 执行任务并验证 talon 回传结果落库
        val dispatched = deviceTaskDispatcher.dispatchShell(publicKey, "echo hello", timeoutSeconds = 30)
        assertEquals(DeviceTaskStatus.DISPATCHED.name, dispatched.status)

        val dispatchedFrame = TalonFrame.parseFrom(shellRequestFuture.get(3, TimeUnit.SECONDS))
        assertTrue(dispatchedFrame.hasExecuteShellRequest())
        assertEquals(dispatched.taskId, dispatchedFrame.executeShellRequest.taskId)
        assertEquals("echo hello", dispatchedFrame.executeShellRequest.script)
        assertEquals(30, dispatchedFrame.executeShellRequest.timeoutSeconds)

        val largeStdout = "x".repeat(65 * 1024) + "\n"
        val resultFrame =
            talonFrame {
                protocolVersion = 1
                id = dispatched.taskId
                this.timestamp = Instant.now().epochSecond
                executeShellResult =
                    executeShellResult {
                        taskId = dispatched.taskId
                        exitCode = 0
                        stdout = largeStdout
                        stderr = ""
                        error = ""
                        finishedAt = Instant.now().epochSecond
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(resultFrame.toByteArray()), true).join()

        val taskDeadline = System.currentTimeMillis() + 2000
        while (deviceTaskMapper.findByTaskId(dispatched.taskId)?.status == DeviceTaskStatus.DISPATCHED.name &&
            System.currentTimeMillis() < taskDeadline
        ) {
            Thread.sleep(20)
        }
        val completed = deviceTaskMapper.findByTaskId(dispatched.taskId)
        assertNotNull(completed)
        assertEquals(DeviceTaskStatus.SUCCEEDED.name, completed?.status)
        assertEquals(0, completed?.exitCode)
        assertEquals(largeStdout, completed?.stdout)

        // 验证管理员查询设备最近任务接口返回已落库的任务记录
        val tasksRes =
            client.send(
                HttpRequest
                    .newBuilder(URI.create("http://localhost:$port/api/v1/devices/$publicKey/tasks"))
                    .header("Authorization", "Bearer $adminToken")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, tasksRes.statusCode())
        val tasksData = objectMapper.readTree(tasksRes.body())["data"]
        assertEquals(1, tasksData.size())
        assertEquals(dispatched.taskId, tasksData[0]["taskId"].asString())
        assertEquals(DeviceTaskStatus.SUCCEEDED.name, tasksData[0]["status"].asString())
        assertEquals(0, tasksData[0]["exitCode"].asInt())

        // 验证向在线设备下发 PrepareWorkspaceRequest 并接收 PrepareWorkspaceResult 回执
        val prepareFuture = deviceWorkspaceManager.prepareWorkspace(publicKey, "pipe-e2e-1")
        val prepareFrame = TalonFrame.parseFrom(prepareRequestFuture.get(3, TimeUnit.SECONDS))
        assertTrue(prepareFrame.hasPrepareWorkspaceRequest())
        assertEquals("pipe-e2e-1", prepareFrame.prepareWorkspaceRequest.pipelineId)

        val prepareReply =
            talonFrame {
                protocolVersion = 1
                id = prepareFrame.id
                this.timestamp = Instant.now().epochSecond
                prepareWorkspaceResult =
                    prepareWorkspaceResult {
                        requestId = prepareFrame.prepareWorkspaceRequest.requestId
                        workspacePath = "/var/lib/talon/workspaces/pipe-e2e-1"
                        error = ""
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(prepareReply.toByteArray()), true).join()
        assertEquals("/var/lib/talon/workspaces/pipe-e2e-1", prepareFuture.get(3, TimeUnit.SECONDS))

        // 验证调度器匹配在线 agent ('ws-node-1')，预分配工作目录后下发 tasks 内的 sh 命令
        val scheduledHandle =
            pipelineScheduler.enqueue(
                pipelineId = "pipe-sched-1",
                script =
                    """
                    pipeline {
                        name 'sched'
                        agent { name 'ws-node-1' }
                        tasks {
                            task('build') {
                                sh 'echo hi'
                            }
                        }
                    }
                    """.trimIndent(),
            )
        val schedFrame = TalonFrame.parseFrom(scheduledPrepareFuture.get(3, TimeUnit.SECONDS))
        assertTrue(schedFrame.hasPrepareWorkspaceRequest())
        assertEquals("pipe-sched-1", schedFrame.prepareWorkspaceRequest.pipelineId)

        val schedReply =
            talonFrame {
                protocolVersion = 1
                id = schedFrame.id
                this.timestamp = Instant.now().epochSecond
                prepareWorkspaceResult =
                    prepareWorkspaceResult {
                        requestId = schedFrame.prepareWorkspaceRequest.requestId
                        workspacePath = "/var/lib/talon/workspaces/pipe-sched-1"
                        error = ""
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(schedReply.toByteArray()), true).join()

        val schedShellFrame = TalonFrame.parseFrom(scheduledShellFuture.get(3, TimeUnit.SECONDS))
        assertTrue(schedShellFrame.hasExecuteShellRequest())
        assertEquals("echo hi", schedShellFrame.executeShellRequest.script)
        assertEquals("/var/lib/talon/workspaces/pipe-sched-1", schedShellFrame.executeShellRequest.workingDir)

        // 验证执行中发送增量日志块时，listTaskRuns 可立即读取实时输出
        val chunkFrame =
            talonFrame {
                protocolVersion = 1
                id = "chunk-1"
                this.timestamp = Instant.now().epochSecond
                executeShellOutputChunk =
                    com.mewrix.noxfalcon.protocol.talon.v1.executeShellOutputChunk {
                        taskId = schedShellFrame.executeShellRequest.taskId
                        stream = com.mewrix.noxfalcon.protocol.talon.v1.ShellOutputStream.SHELL_OUTPUT_STREAM_STDOUT
                        data = "streaming-"
                        seq = 1
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(chunkFrame.toByteArray()), true).join()
        val liveDeadline = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < liveDeadline) {
            val liveTasks = pipelineScheduler.listTaskRuns(scheduledHandle.runId)
            if (liveTasks.firstOrNull()?.stdout == "streaming-") {
                break
            }
            Thread.sleep(20)
        }
        assertEquals("streaming-", pipelineScheduler.listTaskRuns(scheduledHandle.runId).firstOrNull()?.stdout)

        val schedShellReply =
            talonFrame {
                protocolVersion = 1
                id = schedShellFrame.id
                this.timestamp = Instant.now().epochSecond
                executeShellResult =
                    executeShellResult {
                        taskId = schedShellFrame.executeShellRequest.taskId
                        exitCode = 0
                        stdout = "hi\n"
                        stderr = ""
                        error = ""
                        finishedAt = Instant.now().epochSecond
                    }
            }
        ws.sendBinary(ByteBuffer.wrap(schedShellReply.toByteArray()), true).join()

        val schedSnapshot = scheduledHandle.completion.get(3, TimeUnit.SECONDS)
        assertEquals(PipelineRunStatus.SUCCEEDED, schedSnapshot.status)
        assertEquals(publicKey, schedSnapshot.devicePublicKey)
        assertEquals("/var/lib/talon/workspaces/pipe-sched-1", schedSnapshot.workspacePath)

        // 验证运行记录与 task 步骤日志已持久化到 data.db
        val persistedRun = pipelineScheduler.getRun(scheduledHandle.runId)
        assertEquals(PipelineRunStatus.SUCCEEDED, persistedRun?.status)
        val taskRuns = pipelineScheduler.listTaskRuns(scheduledHandle.runId)
        assertEquals(1, taskRuns.size)
        assertEquals("build", taskRuns[0].taskName)
        assertEquals(1, taskRuns[0].stepIndex)
        assertEquals("echo hi", taskRuns[0].script)
        assertEquals("SUCCEEDED", taskRuns[0].status)
        assertEquals(0, taskRuns[0].exitCode)
        assertEquals("hi\n", taskRuns[0].stdout)

        // 验证指定不在线节点时允许入队等待，并在超过排队超时后取消为 CANCELLED
        val waitingHandle =
            pipelineScheduler.enqueue(
                pipelineId = "pipe-missing",
                script = "pipeline { name 'missing'; agent { name 'missing-node' } }",
                queueTimeout = Duration.ofMillis(200),
            )
        assertEquals(PipelineRunStatus.QUEUED, pipelineScheduler.getRun(waitingHandle.runId)?.status)
        val timedOutSnapshot = waitingHandle.completion.get(3, TimeUnit.SECONDS)
        assertEquals(PipelineRunStatus.CANCELLED, timedOutSnapshot.status)
        assertTrue(timedOutSnapshot.errorMessage?.contains("missing-node") == true)

        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join()
        // 等待服务端异步处理关闭帧并清理活跃连接表
        val closeDeadline = System.currentTimeMillis() + 2000
        while (talonWebSocketHandler.isOnline(publicKey) && System.currentTimeMillis() < closeDeadline) {
            Thread.sleep(20)
        }
        assertFalse(talonWebSocketHandler.isOnline(publicKey))

        // 设备离线后下发应直接拒绝
        assertThrows(IllegalStateException::class.java) {
            deviceTaskDispatcher.dispatchShell(publicKey, "echo offline")
        }

        // 验证删除设备时外键级联清理心跳记录
        assertTrue(deviceRegistry.deleteByPublicKey(publicKey))
        assertNull(deviceHeartbeatMapper.findByPublicKey(publicKey))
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
