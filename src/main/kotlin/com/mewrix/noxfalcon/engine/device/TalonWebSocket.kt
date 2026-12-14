package com.mewrix.noxfalcon.engine.device

import com.google.protobuf.InvalidProtocolBufferException
import com.mewrix.noxfalcon.protocol.talon.v1.TalonFrame
import com.mewrix.noxfalcon.protocol.talon.v1.heartbeatAck
import com.mewrix.noxfalcon.protocol.talon.v1.talonFrame
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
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
 * `talon` 设备 WebSocket 连接处理器，维护已验签设备的在线长连接会话。
 */
@Component
class TalonWebSocketHandler(
    private val deviceRegistry: DeviceRegistry,
    private val deviceHeartbeatMapper: DeviceHeartbeatMapper,
) : AbstractWebSocketHandler() {
    private val log = LoggerFactory.getLogger(javaClass)
    private val activeSessions = ConcurrentHashMap<String, WebSocketSession>()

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
        val previous = activeSessions.put(publicKey, session)
        if (previous != null && previous.id != session.id && previous.isOpen) {
            runCatching { previous.close(CloseStatus.GOING_AWAY) }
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
            else -> log.debug("Ignored talon frame payload={} from device={}", frame.payloadCase, publicKey)
        }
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
        session.sendMessage(BinaryMessage(ack.toByteArray()))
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

    companion object {
        const val WS_PATH = "/api/v1/talon/ws"
        const val SUPPORTED_PROTOCOL_VERSION = 1
        private const val ATTR_DEVICE_KEY = "talon.device.publicKey"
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
}
