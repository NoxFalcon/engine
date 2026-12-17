package com.mewrix.noxfalcon.engine.device

import com.google.protobuf.InvalidProtocolBufferException
import com.mewrix.noxfalcon.protocol.talon.v1.ShellOutputStream
import com.mewrix.noxfalcon.protocol.talon.v1.TalonFrame
import com.mewrix.noxfalcon.protocol.talon.v1.heartbeatAck
import com.mewrix.noxfalcon.protocol.talon.v1.talonFrame
import jakarta.servlet.ServletContext
import jakarta.websocket.server.ServerContainer
import org.slf4j.LoggerFactory
import org.springframework.boot.web.server.context.WebServerInitializedEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry
import org.springframework.web.socket.handler.AbstractWebSocketHandler
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * 设备任务执行完成领域事件，用于解耦通知上层编排引擎推进后续节点。
 *
 * @property task 已落库完成的设备任务记录
 */
data class DeviceTaskCompletedEvent(
    val task: DeviceTaskRecord,
)

/**
 * 设备工作目录预分配结果领域事件，用于通知 [DeviceWorkspaceManager] 完成异步等待。
 *
 * @property devicePublicKey 设备公钥标识
 * @property requestId 预分配请求唯一标识
 * @property workspacePath 分配后的工作目录路径
 * @property error 失败时的英文错误描述
 */
data class PrepareWorkspaceResultEvent(
    val devicePublicKey: String,
    val requestId: String,
    val workspacePath: String,
    val error: String,
)

/**
 * 设备任务执行过程中的增量标准输出/错误流事件，用于内存直推给 SSE 订阅者。
 *
 * @property taskId 设备任务 ID
 * @property stream 输出流类型（`stdout` 或 `stderr`）
 * @property data 增量输出文本
 * @property seq 块序号
 */
data class DeviceTaskOutputChunkEvent(
    val taskId: String,
    val stream: String,
    val data: String,
    val seq: Long,
)

/**
 * `talon` 设备 WebSocket 连接处理器，维护已验签设备的在线长连接会话。
 */
@Component
class TalonWebSocketHandler(
    private val deviceRegistry: DeviceRegistry,
    private val deviceHeartbeatMapper: DeviceHeartbeatMapper,
    private val deviceTaskMapper: DeviceTaskMapper,
    private val eventPublisher: ApplicationEventPublisher,
) : AbstractWebSocketHandler() {
    private val log = LoggerFactory.getLogger(javaClass)
    private val activeSessions = ConcurrentHashMap<String, WebSocketSession>()
    private val lastSeenNanos = ConcurrentHashMap<String, Long>()

    /**
     * 握手成功后绑定设备公钥与会话，并在重连时替换旧连接。
     *
     * @param session 已建立的 WebSocket 会话
     */
    override fun afterConnectionEstablished(session: WebSocketSession) {
        val rawPublicKey = session.handshakeHeaders.getFirst(TalonRequestVerifier.PUBLIC_KEY_HEADER)
        val publicKey = rawPublicKey?.let(deviceRegistry::normalizeEd25519PublicKey)
        if (publicKey == null || deviceRegistry.findByPublicKey(publicKey) == null) {
            session.close(CloseStatus.POLICY_VIOLATION)
            return
        }

        session.attributes[ATTR_DEVICE_KEY] = publicKey
        lastSeenNanos[session.id] = System.nanoTime()
        val previous = activeSessions.put(publicKey, session)
        if (previous != null && previous.id != session.id) {
            lastSeenNanos.remove(previous.id)
            if (previous.isOpen) {
                runCatching { previous.close(CloseStatus.GOING_AWAY) }
            }
        }
        log.info("Talon WebSocket connected: device={}", publicKey)
    }

    /**
     * 解析设备发送的 Protobuf 二进制帧并按负载类型分发处理。
     *
     * @param session 当前 WebSocket 会话
     * @param message 二进制消息帧
     */
    override fun handleBinaryMessage(
        session: WebSocketSession,
        message: BinaryMessage,
    ) {
        val publicKey = session.attributes[ATTR_DEVICE_KEY] as? String ?: return
        lastSeenNanos[session.id] = System.nanoTime()
        val frame =
            try {
                TalonFrame.parseFrom(message.payload)
            } catch (ex: InvalidProtocolBufferException) {
                log.warn("Invalid protobuf frame from device={}", publicKey, ex)
                runCatching { session.close(CloseStatus.BAD_DATA) }
                return
            }

        if (frame.protocolVersion != SUPPORTED_PROTOCOL_VERSION) {
            log.warn(
                "Unsupported protocol version {} from device={}",
                frame.protocolVersion,
                publicKey,
            )
            runCatching { session.close(CloseStatus.POLICY_VIOLATION) }
            return
        }

        when (frame.payloadCase) {
            TalonFrame.PayloadCase.HEARTBEAT -> handleHeartbeat(session, publicKey, frame)
            TalonFrame.PayloadCase.EXECUTE_SHELL_RESULT -> handleExecuteShellResult(publicKey, frame)
            TalonFrame.PayloadCase.EXECUTE_SHELL_OUTPUT_CHUNK -> handleExecuteShellOutputChunk(publicKey, frame)
            TalonFrame.PayloadCase.PREPARE_WORKSPACE_RESULT -> handlePrepareWorkspaceResult(publicKey, frame)
            else -> log.debug("Ignored talon frame payload={} from device={}", frame.payloadCase, publicKey)
        }
    }

    /**
     * 向指定在线设备发送 Protobuf 二进制帧。
     *
     * @param normalizedPublicKey 规范化后的 Ed25519 公钥
     * @param frame 待发送的 [TalonFrame]
     * @return 发送成功返回 `true`，设备离线或发送失败返回 `false`
     */
    fun sendFrame(
        normalizedPublicKey: String,
        frame: TalonFrame,
    ): Boolean {
        val session = getSession(normalizedPublicKey) ?: return false
        return try {
            synchronized(session) {
                if (!session.isOpen) {
                    return false
                }
                session.sendMessage(BinaryMessage(frame.toByteArray()))
            }
            true
        } catch (ex: Exception) {
            log.warn("Failed to send frame to device={}", normalizedPublicKey, ex)
            false
        }
    }

    /**
     * 处理设备回传的 Shell 执行结果并回写任务终态（校验任务归属当前设备）。
     *
     * @param publicKey 设备唯一标识
     * @param frame 接收到的结果帧
     */
    private fun handleExecuteShellResult(
        publicKey: String,
        frame: TalonFrame,
    ) {
        val result = frame.executeShellResult
        val existing = deviceTaskMapper.findByTaskId(result.taskId)
        if (existing == null || existing.devicePublicKey != publicKey) {
            log.warn(
                "Ignored shell result for unknown or mismatched taskId={} from device={}",
                result.taskId,
                publicKey,
            )
            return
        }

        val status =
            if (result.error.isBlank() && result.exitCode == 0) {
                DeviceTaskStatus.SUCCEEDED.name
            } else {
                DeviceTaskStatus.FAILED.name
            }
        val finishedAt = if (result.finishedAt > 0) result.finishedAt else Instant.now().epochSecond
        val updated =
            deviceTaskMapper.completeTask(
                taskId = result.taskId,
                status = status,
                exitCode = result.exitCode,
                stdout = result.stdout,
                stderr = result.stderr,
                error = result.error.ifBlank { null },
                finishedAt = finishedAt,
            )
        if (updated > 0) {
            deviceTaskMapper.findByTaskId(result.taskId)?.let {
                eventPublisher.publishEvent(DeviceTaskCompletedEvent(it))
            }
        }
    }

    /**
     * 校验设备任务归属后转发 Shell 增量输出块事件（不写数据库，仅实时推送）。
     *
     * @param publicKey 设备唯一标识
     * @param frame 接收到的增量输出帧
     */
    private fun handleExecuteShellOutputChunk(
        publicKey: String,
        frame: TalonFrame,
    ) {
        val chunk = frame.executeShellOutputChunk
        val existing = deviceTaskMapper.findByTaskId(chunk.taskId)
        if (existing == null || existing.devicePublicKey != publicKey) {
            return
        }
        val stream =
            when (chunk.stream) {
                ShellOutputStream.SHELL_OUTPUT_STREAM_STDERR -> "stderr"
                else -> "stdout"
            }
        eventPublisher.publishEvent(
            DeviceTaskOutputChunkEvent(
                taskId = chunk.taskId,
                stream = stream,
                data = chunk.data,
                seq = chunk.seq,
            ),
        )
    }

    /**
     * 转发设备回传的工作目录预分配结果事件，交由 [DeviceWorkspaceManager] 匹配对应请求。
     *
     * @param publicKey 设备唯一标识
     * @param frame 接收到的预分配结果帧
     */
    private fun handlePrepareWorkspaceResult(
        publicKey: String,
        frame: TalonFrame,
    ) {
        val result = frame.prepareWorkspaceResult
        eventPublisher.publishEvent(
            PrepareWorkspaceResultEvent(
                devicePublicKey = publicKey,
                requestId = result.requestId,
                workspacePath = result.workspacePath,
                error = result.error,
            ),
        )
    }

    /**
     * 落库设备心跳运行信息并回传 `HeartbeatAck` 确认帧。
     *
     * @param session 当前 WebSocket 会话
     * @param publicKey 设备唯一标识（规范化后的 Ed25519 公钥）
     * @param request 接收到的心跳帧
     */
    private fun handleHeartbeat(
        session: WebSocketSession,
        publicKey: String,
        request: TalonFrame,
    ) {
        val now = Instant.now().epochSecond
        val hb = request.heartbeat
        deviceHeartbeatMapper.upsert(
            publicKey = publicKey,
            os = hb.os.trim(),
            arch = hb.arch.trim(),
            agentVersion = hb.agentVersion.trim(),
            lastSeenAt = now,
        )

        val ack =
            talonFrame {
                protocolVersion = SUPPORTED_PROTOCOL_VERSION
                id = request.id
                timestamp = now
                heartbeatAck =
                    heartbeatAck {
                        serverTime = now
                    }
            }
        synchronized(session) {
            session.sendMessage(BinaryMessage(ack.toByteArray()))
        }
    }

    /**
     * 连接关闭时按会话实例精确清理，避免并发重连误删新会话。
     *
     * @param session 已关闭的 WebSocket 会话
     * @param status 关闭状态
     */
    override fun afterConnectionClosed(
        session: WebSocketSession,
        status: CloseStatus,
    ) {
        lastSeenNanos.remove(session.id)
        val publicKey = session.attributes[ATTR_DEVICE_KEY] as? String ?: return
        if (activeSessions.remove(publicKey, session)) {
            log.info("Talon WebSocket disconnected: device={}, code={}", publicKey, status.code)
        }
    }

    /**
     * 传输层异常时清理会话并关闭底层连接。
     *
     * @param session 异常的 WebSocket 会话
     * @param exception 传输异常
     */
    override fun handleTransportError(
        session: WebSocketSession,
        exception: Throwable,
    ) {
        lastSeenNanos.remove(session.id)
        val publicKey = session.attributes[ATTR_DEVICE_KEY] as? String
        log.warn("Talon WebSocket transport error: device={}", publicKey, exception)
        if (publicKey != null) {
            activeSessions.remove(publicKey, session)
        }
        if (session.isOpen) {
            runCatching { session.close(CloseStatus.SERVER_ERROR) }
        }
    }

    /**
     * 查询指定设备当前是否持有活跃 WebSocket 连接。
     *
     * @param normalizedPublicKey 规范化后的 Ed25519 公钥
     * @return 在线返回 `true`
     */
    fun isOnline(normalizedPublicKey: String): Boolean = activeSessions[normalizedPublicKey]?.isOpen == true

    /**
     * 获取指定设备当前的活跃 WebSocket 会话。
     *
     * @param normalizedPublicKey 规范化后的 Ed25519 公钥
     * @return 活跃会话，离线时返回 `null`
     */
    fun getSession(normalizedPublicKey: String): WebSocketSession? =
        activeSessions[normalizedPublicKey]?.takeIf { it.isOpen }

    /**
     * 定时巡检并清理超过心跳超时阈值的僵尸 WebSocket 会话，避免半开连接长期显示在线。
     */
    @Scheduled(fixedDelay = STALE_SESSION_SWEEP_INTERVAL_MS)
    fun evictStaleSessionsScheduled() {
        evictStaleSessions()
    }

    /**
     * 扫描并驱逐超过 [maxIdleNanos] 未收到任何消息的僵尸会话。
     *
     * @param nowNanos 当前单调时钟纳秒值
     * @param maxIdleNanos 最大允许空闲纳秒数
     * @return 本次清理的会话数量
     */
    fun evictStaleSessions(
        nowNanos: Long = System.nanoTime(),
        maxIdleNanos: Long = MAX_IDLE_NANOS,
    ): Int {
        var evicted = 0
        for ((publicKey, session) in activeSessions.entries) {
            val lastSeen = lastSeenNanos[session.id] ?: nowNanos
            if (nowNanos - lastSeen >= maxIdleNanos) {
                if (activeSessions.remove(publicKey, session)) {
                    evicted++
                    lastSeenNanos.remove(session.id)
                    log.warn("Evicted stale Talon WebSocket session: device={}", publicKey)
                    if (session.isOpen) {
                        runCatching { session.close(CloseStatus.SESSION_NOT_RELIABLE) }
                    }
                }
            }
        }
        return evicted
    }

    companion object {
        const val WS_PATH = "/api/v1/talon/ws"
        const val SUPPORTED_PROTOCOL_VERSION = 1
        private const val ATTR_DEVICE_KEY = "talon.device.publicKey"
        private const val STALE_SESSION_SWEEP_INTERVAL_MS = 30_000L
        private const val MAX_IDLE_NANOS = 90_000_000_000L
    }
}

/**
 * `talon` WebSocket 端点注册配置。
 */
@Configuration
@EnableWebSocket
class TalonWebSocketConfiguration(
    private val talonWebSocketHandler: TalonWebSocketHandler,
) : WebSocketConfigurer {
    /**
     * 注册 `/api/v1/talon/ws` 处理器并放开握手 Origin 限制。
     *
     * @param registry WebSocket 处理器注册表
     */
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry
            .addHandler(talonWebSocketHandler, TalonWebSocketHandler.WS_PATH)
            .setAllowedOrigins("*")
    }

    /**
     * 在嵌入式 Web 容器就绪后调大 WebSocket 二进制与文本消息缓冲区上限，避免大体积脚本输出触发 `1009 MESSAGE_TOO_BIG` 断连。
     *
     * @param servletContext 当前 Servlet 上下文
     * @return Web 容器初始化事件监听器
     */
    @Bean
    fun webSocketBufferCustomizer(servletContext: ServletContext): ApplicationListener<WebServerInitializedEvent> =
        ApplicationListener {
            val container = servletContext.getAttribute(ServerContainer::class.java.name) as? ServerContainer
            container?.defaultMaxBinaryMessageBufferSize = MAX_BINARY_MESSAGE_BUFFER_BYTES
            container?.defaultMaxTextMessageBufferSize = MAX_TEXT_MESSAGE_BUFFER_BYTES
        }

    companion object {
        const val MAX_BINARY_MESSAGE_BUFFER_BYTES = 10 * 1024 * 1024
        const val MAX_TEXT_MESSAGE_BUFFER_BYTES = 1024 * 1024
    }
}
