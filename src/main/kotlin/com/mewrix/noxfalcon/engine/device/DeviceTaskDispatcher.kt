package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.protocol.talon.v1.cancelTaskRequest
import com.mewrix.noxfalcon.protocol.talon.v1.executeShellRequest
import com.mewrix.noxfalcon.protocol.talon.v1.talonFrame
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 设备原子任务下发器，供上层编排引擎向在线 `talon` 设备下发执行指令并记录任务状态。
 */
@Component
class DeviceTaskDispatcher(
    private val deviceRegistry: DeviceRegistry,
    private val deviceTaskMapper: DeviceTaskMapper,
    private val talonWebSocketHandler: TalonWebSocketHandler,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val pendingCompletions = ConcurrentHashMap<String, CompletableFuture<DeviceTaskRecord>>()

    /**
     * 服务启动就绪时收敛遗留的未完成设备任务，避免因异常退出导致任务永久悬挂。
     *
     * @return 被收敛为 `FAILED` 的任务数量
     */
    @EventListener(ApplicationReadyEvent::class)
    fun recoverIncompleteTasks(): Int {
        val recovered =
            deviceTaskMapper.failIncompleteTasks(
                error = STARTUP_RECOVERY_ERROR,
                finishedAt = Instant.now().epochSecond,
            )
        if (recovered > 0) {
            log.warn("Recovered {} incomplete device task(s) on startup", recovered)
        }
        return recovered
    }

    /**
     * 定时巡检已超时的未完成设备任务，防止设备掉线或回执丢失导致任务与工作流永久悬挂。
     */
    @Scheduled(fixedDelay = TIMEOUT_WATCHDOG_INTERVAL_MS)
    fun expireTimedOutTasksScheduled() {
        expireTimedOutTasks()
    }

    /**
     * 扫描并收敛超过 `timeoutSeconds + graceSeconds` 仍未完成的设备任务，并发布完成事件通知编排引擎。
     *
     * @param nowEpochSeconds 当前时间戳（Unix 秒）
     * @param graceSeconds 服务端宽限秒数
     * @return 本次收敛的超时任务数量
     */
    fun expireTimedOutTasks(
        nowEpochSeconds: Long = Instant.now().epochSecond,
        graceSeconds: Long = DEFAULT_TIMEOUT_GRACE_SECONDS,
    ): Int {
        val candidates = deviceTaskMapper.listTimedOutTasks(nowEpochSeconds, graceSeconds)
        var expired = 0
        for (task in candidates) {
            val error = "Device task timed out on engine after ${task.timeoutSeconds}s (+${graceSeconds}s grace)"
            val updated =
                deviceTaskMapper.completeTask(
                    taskId = task.taskId,
                    status = DeviceTaskStatus.FAILED.name,
                    exitCode = null,
                    stdout = null,
                    stderr = null,
                    error = error,
                    finishedAt = nowEpochSeconds,
                )
            if (updated > 0) {
                expired++
                log.warn("Expired timed-out device task: taskId={}, device={}", task.taskId, task.devicePublicKey)
                deviceTaskMapper.findByTaskId(task.taskId)?.let {
                    eventPublisher.publishEvent(DeviceTaskCompletedEvent(it))
                }
            }
        }
        return expired
    }

    /**
     * 向指定在线设备下发 Shell 脚本执行任务。
     *
     * @param devicePublicKey 目标设备公钥
     * @param script Shell 脚本内容（非空）
     * @param timeoutSeconds 超时时间（秒，必须大于 0）
     * @param workingDir 可选指定执行工作目录（为空时由设备使用默认工作目录）
     * @return 已下发的任务记录
     */
    fun dispatchShell(
        devicePublicKey: String,
        script: String,
        timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
        workingDir: String? = null,
        onTaskCreated: (String) -> Unit = {},
    ): DeviceTaskRecord {
        require(script.isNotBlank()) { "Shell script must not be blank" }
        require(timeoutSeconds > 0) { "Timeout seconds must be positive" }

        val normalizedKey =
            deviceRegistry.normalizeEd25519PublicKey(devicePublicKey)
                ?: throw IllegalArgumentException("Invalid device public key")
        deviceRegistry.findByPublicKey(normalizedKey)
            ?: throw IllegalStateException("Device is not registered")
        check(talonWebSocketHandler.isOnline(normalizedKey)) { "Device is offline" }

        val taskId = UUID.randomUUID().toString()
        val now = Instant.now().epochSecond
        deviceTaskMapper.insert(
            taskId = taskId,
            devicePublicKey = normalizedKey,
            action = ACTION_SHELL,
            script = script,
            timeoutSeconds = timeoutSeconds,
            status = DeviceTaskStatus.PENDING.name,
            createdAt = now,
        )
        onTaskCreated(taskId)

        val frame =
            talonFrame {
                protocolVersion = TalonWebSocketHandler.SUPPORTED_PROTOCOL_VERSION
                id = taskId
                timestamp = now
                executeShellRequest =
                    executeShellRequest {
                        this.taskId = taskId
                        this.script = script
                        this.timeoutSeconds = timeoutSeconds
                        if (!workingDir.isNullOrBlank()) {
                            this.workingDir = workingDir
                        }
                    }
            }

        if (!talonWebSocketHandler.sendFrame(normalizedKey, frame)) {
            deviceTaskMapper.completeTask(
                taskId = taskId,
                status = DeviceTaskStatus.FAILED.name,
                exitCode = null,
                stdout = null,
                stderr = null,
                error = "Failed to dispatch frame over WebSocket",
                finishedAt = Instant.now().epochSecond,
            )
            throw IllegalStateException("Failed to dispatch task to device")
        }

        deviceTaskMapper.updateStatus(taskId, DeviceTaskStatus.DISPATCHED.name)
        return requireNotNull(deviceTaskMapper.findByTaskId(taskId))
    }

    /**
     * 下发 Shell 脚本并异步等待设备回传终态结果。
     *
     * @param devicePublicKey 目标设备公钥
     * @param script Shell 脚本内容（非空）
     * @param timeoutSeconds 超时时间（秒，必须大于 0）
     * @param workingDir 可选指定执行工作目录
     * @return 承载终态 [DeviceTaskRecord] 的 [CompletableFuture]
     */
    fun dispatchShellAndWait(
        devicePublicKey: String,
        script: String,
        timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
        workingDir: String? = null,
        onDispatched: (DeviceTaskRecord) -> Unit = {},
    ): CompletableFuture<DeviceTaskRecord> {
        val future = CompletableFuture<DeviceTaskRecord>()
        val dispatched =
            dispatchShell(
                devicePublicKey = devicePublicKey,
                script = script,
                timeoutSeconds = timeoutSeconds,
                workingDir = workingDir,
                onTaskCreated = { taskId ->
                    pendingCompletions[taskId] = future
                    onDispatched(
                        DeviceTaskRecord(
                            taskId = taskId,
                            devicePublicKey = devicePublicKey,
                            action = ACTION_SHELL,
                            script = script,
                            timeoutSeconds = timeoutSeconds,
                            status = DeviceTaskStatus.PENDING.name,
                            exitCode = null,
                            stdout = null,
                            stderr = null,
                            error = null,
                            createdAt = Instant.now().epochSecond,
                            finishedAt = null,
                        ),
                    )
                },
            )

        val latest = deviceTaskMapper.findByTaskId(dispatched.taskId)
        if (latest != null &&
            latest.status != DeviceTaskStatus.PENDING.name &&
            latest.status != DeviceTaskStatus.DISPATCHED.name
        ) {
            pendingCompletions.remove(dispatched.taskId)
            future.complete(latest)
            return future
        }

        return future
            .orTimeout(timeoutSeconds.toLong() + DEFAULT_TIMEOUT_GRACE_SECONDS, TimeUnit.SECONDS)
            .whenComplete { _, _ -> pendingCompletions.remove(dispatched.taskId) }
    }

    /**
     * 监听设备任务完成事件，唤醒对应异步等待中的任务调用方。
     *
     * @param event 设备任务完成领域事件
     */
    @EventListener
    fun onTaskCompleted(event: DeviceTaskCompletedEvent) {
        pendingCompletions.remove(event.task.taskId)?.complete(event.task)
    }

    /**
     * 向目标设备发送取消指令并尝试将未完成的任务标记为 `CANCELLED`。
     *
     * @param taskId 待取消的任务 ID
     * @return 成功下发取消帧返回 `true`
     */
    fun cancelTask(taskId: String): Boolean {
        val existing = deviceTaskMapper.findByTaskId(taskId) ?: return false
        val now = Instant.now().epochSecond
        deviceTaskMapper.completeTask(
            taskId = taskId,
            status = DeviceTaskStatus.CANCELLED.name,
            exitCode = null,
            stdout = null,
            stderr = null,
            error = "Cancelled by user",
            finishedAt = now,
        )
        val frame =
            talonFrame {
                protocolVersion = TalonWebSocketHandler.SUPPORTED_PROTOCOL_VERSION
                id = "$taskId-cancel"
                timestamp = now
                cancelTaskRequest =
                    cancelTaskRequest {
                        this.taskId = taskId
                    }
            }
        val sent = talonWebSocketHandler.sendFrame(existing.devicePublicKey, frame)
        deviceTaskMapper.findByTaskId(taskId)?.let { cancelledRecord ->
            pendingCompletions.remove(taskId)?.complete(cancelledRecord)
        }
        return sent
    }

    companion object {
        const val ACTION_SHELL = "shell"
        const val DEFAULT_TIMEOUT_SECONDS = 60
        const val DEFAULT_TIMEOUT_GRACE_SECONDS = 15L
        const val TIMEOUT_WATCHDOG_INTERVAL_MS = 10_000L
        const val STARTUP_RECOVERY_ERROR = "Engine restarted before task completed"
    }
}
