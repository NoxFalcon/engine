package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.protocol.talon.v1.prepareWorkspaceRequest
import com.mewrix.noxfalcon.protocol.talon.v1.talonFrame
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 设备工作目录预分配管理器，向在线 `talon` 节点下发工作目录预分配请求并异步等待回执。
 */
@Component
class DeviceWorkspaceManager(
    private val deviceRegistry: DeviceRegistry,
    private val talonWebSocketHandler: TalonWebSocketHandler,
) {
    private val pendingRequests = ConcurrentHashMap<String, PendingWorkspaceRequest>()

    /**
     * 请求指定在线 `talon` 节点为流水线预先分配工作目录。
     *
     * @param devicePublicKey 目标设备公钥
     * @param pipelineId 流水线唯一标识
     * @param timeout 等待回执的超时时间
     * @return 承载 `talon` 返回工作目录路径的 [CompletableFuture]
     */
    fun prepareWorkspace(
        devicePublicKey: String,
        pipelineId: String,
        timeout: Duration = DEFAULT_TIMEOUT,
    ): CompletableFuture<String> {
        val normalizedKey =
            deviceRegistry.normalizeEd25519PublicKey(devicePublicKey)
                ?: return CompletableFuture.failedFuture(
                    IllegalArgumentException("Invalid device public key"),
                )
        val trimmedPipelineId = pipelineId.trim()
        if (trimmedPipelineId.isEmpty()) {
            return CompletableFuture.failedFuture(
                IllegalArgumentException("pipelineId must not be blank"),
            )
        }

        val requestId = UUID.randomUUID().toString()
        val future = CompletableFuture<String>()
        pendingRequests[requestId] = PendingWorkspaceRequest(normalizedKey, future)

        val frame =
            talonFrame {
                protocolVersion = SUPPORTED_PROTOCOL_VERSION
                id = requestId
                timestamp = Instant.now().epochSecond
                prepareWorkspaceRequest =
                    prepareWorkspaceRequest {
                        this.requestId = requestId
                        this.pipelineId = trimmedPipelineId
                    }
            }

        if (!talonWebSocketHandler.sendFrame(normalizedKey, frame)) {
            pendingRequests.remove(requestId)
            return CompletableFuture.failedFuture(
                IllegalStateException("Target device is offline or unreachable: $normalizedKey"),
            )
        }

        return future
            .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete { _, _ -> pendingRequests.remove(requestId) }
    }

    /**
     * 监听 `talon` 回传的工作目录预分配结果事件，校验设备归属后完成对应请求。
     *
     * @param event 工作目录预分配结果事件
     */
    @EventListener
    fun onPrepareWorkspaceResult(event: PrepareWorkspaceResultEvent) {
        val pending = pendingRequests[event.requestId] ?: return
        if (pending.devicePublicKey != event.devicePublicKey) {
            return
        }
        pendingRequests.remove(event.requestId)
        if (event.error.isNotBlank()) {
            pending.future.completeExceptionally(IllegalStateException(event.error))
            return
        }
        if (event.workspacePath.isBlank()) {
            pending.future.completeExceptionally(IllegalStateException("Talon returned blank workspace path"))
            return
        }
        pending.future.complete(event.workspacePath)
    }

    private data class PendingWorkspaceRequest(
        val devicePublicKey: String,
        val future: CompletableFuture<String>,
    )

    companion object {
        private const val SUPPORTED_PROTOCOL_VERSION = 1
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
