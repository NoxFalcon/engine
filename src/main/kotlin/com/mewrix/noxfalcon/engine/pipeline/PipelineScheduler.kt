package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.device.DeviceRegistry
import com.mewrix.noxfalcon.engine.device.DeviceTaskDispatcher
import com.mewrix.noxfalcon.engine.device.DeviceTaskStatus
import com.mewrix.noxfalcon.engine.device.DeviceWorkspaceManager
import com.mewrix.noxfalcon.engine.device.RegisteredDevice
import com.mewrix.noxfalcon.engine.device.TalonWebSocketHandler
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineAgent
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineBlockDsl
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDslException
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineStep
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 流水线运行任务状态。
 */
enum class PipelineRunStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    TIMED_OUT,
    CANCELLED,
}

/**
 * 流水线单次运行快照。
 *
 * @property runId 运行唯一标识
 * @property pipelineId 所属流水线 ID
 * @property status 当前运行状态
 * @property devicePublicKey 匹配到的目标设备公钥（未指定 `agent` 或未匹配前为 `null`）
 * @property workspacePath 预分配后的节点工作目录路径（未分配时为 `null`）
 * @property errorMessage 错误描述或等待提示
 * @property durationMs 执行耗时（毫秒，未结束时为 `null`）
 * @property queuedAt 入队时间（Unix 秒）
 * @property startedAt 开始执行时间（Unix 秒）
 * @property finishedAt 完成时间（Unix 秒）
 */
data class PipelineRunSnapshot(
    val runId: String,
    val pipelineId: String,
    val status: PipelineRunStatus,
    val devicePublicKey: String? = null,
    val workspacePath: String? = null,
    val errorMessage: String? = null,
    val durationMs: Long? = null,
    val queuedAt: Long,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
)

/**
 * 入队调度返回的运行句柄。
 *
 * @property runId 运行唯一标识
 * @property completion 完成回调 Future
 */
data class PipelineRunHandle(
    val runId: String,
    val completion: CompletableFuture<PipelineRunSnapshot>,
)

/**
 * 参考 Jenkins Queue 模型的流水线调度器：支持离线节点入队等待、节点上线自动调度、非阻塞队头跳过与等待超时取消。
 */
@Component
class PipelineScheduler(
    private val pipelineDsl: PipelineDsl,
    private val sandboxRuntime: PipelineSandboxRuntime,
    private val deviceRegistry: DeviceRegistry? = null,
    private val talonWebSocketHandler: TalonWebSocketHandler? = null,
    private val deviceWorkspaceManager: DeviceWorkspaceManager? = null,
    private val deviceTaskDispatcher: DeviceTaskDispatcher? = null,
    maxConcurrentRuns: Int = DEFAULT_MAX_CONCURRENT_RUNS,
) : SmartLifecycle {
    @Autowired
    constructor(
        pipelineDsl: PipelineDsl,
        sandboxRuntime: PipelineSandboxRuntime,
        deviceRegistry: DeviceRegistry,
        talonWebSocketHandler: TalonWebSocketHandler,
        deviceWorkspaceManager: DeviceWorkspaceManager,
        deviceTaskDispatcher: DeviceTaskDispatcher,
    ) : this(
        pipelineDsl = pipelineDsl,
        sandboxRuntime = sandboxRuntime,
        deviceRegistry = deviceRegistry,
        talonWebSocketHandler = talonWebSocketHandler,
        deviceWorkspaceManager = deviceWorkspaceManager,
        deviceTaskDispatcher = deviceTaskDispatcher,
        maxConcurrentRuns = DEFAULT_MAX_CONCURRENT_RUNS,
    )

    constructor(
        pipelineDsl: PipelineDsl,
        sandboxRuntime: PipelineSandboxRuntime,
        maxConcurrentRuns: Int,
    ) : this(
        pipelineDsl = pipelineDsl,
        sandboxRuntime = sandboxRuntime,
        deviceRegistry = null,
        talonWebSocketHandler = null,
        deviceWorkspaceManager = null,
        deviceTaskDispatcher = null,
        maxConcurrentRuns = maxConcurrentRuns,
    )

    init {
        require(maxConcurrentRuns > 0) { "maxConcurrentRuns must be positive" }
    }

    private val queueLock = ReentrantLock()
    private val wakeCondition = queueLock.newCondition()
    private val pendingQueue = ArrayList<QueuedRun>()
    private val runs = ConcurrentHashMap<String, PipelineRunSnapshot>()
    private val sequenceOrder = ConcurrentHashMap<String, Long>()
    private val nextSequence =
        java.util.concurrent.atomic
            .AtomicLong(0)
    private val concurrencySlots = Semaphore(maxConcurrentRuns)
    private val lifecycleRunning = AtomicBoolean(false)

    @Volatile
    private var dispatcherThread: Thread? = null

    /**
     * 校验脚本后将流水线加入等待队列；若目标节点当前不在线，则保持 `QUEUED` 等待上线或超时取消。
     *
     * @param pipelineId 流水线唯一标识
     * @param script Groovy 流水线脚本文本
     * @param timeout 单次执行超时时间
     * @param queueTimeout 等待离线节点上线的最大排队时间
     * @return 运行句柄 [PipelineRunHandle]
     */
    fun enqueue(
        pipelineId: String,
        script: String,
        timeout: Duration = PipelineSandboxRuntime.DEFAULT_TIMEOUT,
        queueTimeout: Duration = DEFAULT_QUEUE_TIMEOUT,
    ): PipelineRunHandle {
        val definition = pipelineDsl.validateForSave(script)
        val agentName = (definition.agent as? PipelineAgent.Named)?.name
        val initialMessage =
            if (agentName != null && findOnlineDevice(agentName) == null) {
                "Waiting for agent '$agentName' to come online"
            } else {
                null
            }

        val runId = UUID.randomUUID().toString()
        val now = Instant.now().epochSecond
        sequenceOrder[runId] = nextSequence.incrementAndGet()
        runs[runId] =
            PipelineRunSnapshot(
                runId = runId,
                pipelineId = pipelineId,
                status = PipelineRunStatus.QUEUED,
                errorMessage = initialMessage,
                queuedAt = now,
            )

        val completion = CompletableFuture<PipelineRunSnapshot>()
        val queued =
            QueuedRun(
                runId = runId,
                pipelineId = pipelineId,
                script = script,
                agentName = agentName,
                timeout = timeout,
                queueDeadlineNanos = System.nanoTime() + queueTimeout.toNanos(),
                completion = completion,
            )

        queueLock.withLock {
            pendingQueue.add(queued)
            wakeCondition.signalAll()
        }
        return PipelineRunHandle(runId = runId, completion = completion)
    }

    /**
     * 取消尚在队列中等待的任务；若任务已进入运行或终态则返回 `false`。
     *
     * @param runId 运行唯一标识
     * @return 成功从队列移除并取消返回 `true`
     */
    fun cancelQueued(runId: String): Boolean {
        val removed =
            queueLock.withLock {
                val index = pendingQueue.indexOfFirst { it.runId == runId }
                if (index >= 0) pendingQueue.removeAt(index) else null
            } ?: return false

        val cancelled =
            runs[runId]!!.copy(
                status = PipelineRunStatus.CANCELLED,
                errorMessage = "Cancelled while waiting in queue",
                finishedAt = Instant.now().epochSecond,
            )
        runs[runId] = cancelled
        removed.completion.complete(cancelled)
        return true
    }

    /**
     * 按运行 ID 查询当前内存态运行快照。
     *
     * @param runId 运行唯一标识
     * @return 运行快照，不存在时返回 `null`
     */
    fun getRun(runId: String): PipelineRunSnapshot? = runs[runId]

    /**
     * 按提交顺序倒序查询指定流水线的内存态运行快照列表。
     *
     * @param pipelineId 流水线唯一标识
     * @return 运行快照列表
     */
    fun listRuns(pipelineId: String): List<PipelineRunSnapshot> =
        runs.values
            .filter { it.pipelineId == pipelineId }
            .sortedByDescending { sequenceOrder[it.runId] ?: 0L }

    /**
     * 启动后台虚拟线程调度循环。
     */
    override fun start() {
        if (!lifecycleRunning.compareAndSet(false, true)) {
            return
        }
        dispatcherThread =
            Thread
                .ofVirtual()
                .name("noxfalcon-pipeline-scheduler")
                .start(::dispatchLoop)
    }

    /**
     * 停止调度循环并唤醒中断调度线程。
     */
    override fun stop() {
        if (!lifecycleRunning.compareAndSet(true, false)) {
            return
        }
        queueLock.withLock {
            wakeCondition.signalAll()
        }
        dispatcherThread?.interrupt()
        dispatcherThread = null
    }

    override fun isRunning(): Boolean = lifecycleRunning.get()

    private fun dispatchLoop() {
        while (lifecycleRunning.get()) {
            try {
                maintainQueue()
                queueLock.withLock {
                    if (lifecycleRunning.get()) {
                        wakeCondition.await(MAINTAIN_INTERVAL_MS, TimeUnit.MILLISECONDS)
                    }
                }
            } catch (_: InterruptedException) {
                if (!lifecycleRunning.get()) {
                    return
                }
            }
        }
    }

    private fun maintainQueue() {
        val readyToDispatch = mutableListOf<Pair<QueuedRun, RegisteredDevice?>>()
        val expiredRuns = mutableListOf<QueuedRun>()
        val nowNanos = System.nanoTime()

        queueLock.withLock {
            val iterator = pendingQueue.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (item.agentName != null && deviceRegistry != null && talonWebSocketHandler != null) {
                    val onlineDevice = findOnlineDevice(item.agentName)
                    if (onlineDevice == null) {
                        if (nowNanos >= item.queueDeadlineNanos) {
                            iterator.remove()
                            expiredRuns.add(item)
                        }
                        continue
                    }
                    if (!concurrencySlots.tryAcquire()) {
                        break
                    }
                    iterator.remove()
                    readyToDispatch.add(item to onlineDevice)
                } else {
                    if (!concurrencySlots.tryAcquire()) {
                        break
                    }
                    iterator.remove()
                    readyToDispatch.add(item to null)
                }
            }
        }

        for (expired in expiredRuns) {
            val cancelled =
                runs[expired.runId]!!.copy(
                    status = PipelineRunStatus.CANCELLED,
                    errorMessage = "Cancelled: timed out waiting for agent '${expired.agentName}'",
                    finishedAt = Instant.now().epochSecond,
                )
            runs[expired.runId] = cancelled
            expired.completion.complete(cancelled)
        }

        for ((item, targetDevice) in readyToDispatch) {
            dispatch(item, targetDevice)
        }
    }

    private fun dispatch(
        item: QueuedRun,
        targetDevice: RegisteredDevice?,
    ) {
        val startedAt = Instant.now().epochSecond
        runs.computeIfPresent(item.runId) { _, current ->
            current.copy(
                status = PipelineRunStatus.RUNNING,
                errorMessage = null,
                startedAt = startedAt,
            )
        }

        try {
            val preparationFuture: CompletableFuture<PreparedExecution> =
                if (targetDevice != null && deviceWorkspaceManager != null) {
                    deviceWorkspaceManager
                        .prepareWorkspace(targetDevice.publicKey, item.pipelineId, item.timeout)
                        .thenApply { workspacePath ->
                            PreparedExecution(
                                devicePublicKey = targetDevice.publicKey,
                                workspacePath = workspacePath,
                            )
                        }
                } else {
                    CompletableFuture.completedFuture(PreparedExecution())
                }

            preparationFuture
                .thenCompose { prepared ->
                    val context =
                        PipelineBlockDsl.runtimeContext { taskName, step ->
                            executePipelineStep(prepared, taskName, step)
                        }
                    sandboxRuntime
                        .executeAsync(item.script, context.binding, item.timeout)
                        .thenApply { result ->
                            val status =
                                when (result.status) {
                                    SandboxExecutionStatus.SUCCEEDED -> PipelineRunStatus.SUCCEEDED
                                    SandboxExecutionStatus.FAILED -> PipelineRunStatus.FAILED
                                    SandboxExecutionStatus.TIMED_OUT -> PipelineRunStatus.TIMED_OUT
                                }
                            runs[item.runId]!!.copy(
                                status = status,
                                devicePublicKey = prepared.devicePublicKey,
                                workspacePath = prepared.workspacePath,
                                errorMessage = result.errorMessage,
                                durationMs = result.durationMs,
                                finishedAt = Instant.now().epochSecond,
                            )
                        }
                }.whenComplete { finalSnapshot, ex ->
                    releaseSlotAndWake()
                    val resolved =
                        if (ex != null) {
                            val cause = unwrap(ex)
                            runs[item.runId]!!.copy(
                                status = PipelineRunStatus.FAILED,
                                errorMessage = cause.message ?: cause::class.simpleName,
                                finishedAt = Instant.now().epochSecond,
                            )
                        } else {
                            finalSnapshot
                        }
                    runs[item.runId] = resolved
                    item.completion.complete(resolved)
                }
        } catch (ex: Throwable) {
            releaseSlotAndWake()
            val failedSnapshot =
                runs[item.runId]!!.copy(
                    status = PipelineRunStatus.FAILED,
                    errorMessage = ex.message ?: ex::class.simpleName,
                    finishedAt = Instant.now().epochSecond,
                )
            runs[item.runId] = failedSnapshot
            item.completion.complete(failedSnapshot)
        }
    }

    private fun executePipelineStep(
        prepared: PreparedExecution,
        taskName: String,
        step: PipelineStep,
    ) {
        when (step) {
            is PipelineStep.Shell -> {
                val deviceKey =
                    prepared.devicePublicKey
                        ?: throw PipelineDslException(
                            message = "Pipeline must declare 'agent' to execute 'sh' steps",
                            messageTag = "pipeline.dsl.error.agent_required_for_sh",
                        )
                val dispatcher =
                    deviceTaskDispatcher
                        ?: throw IllegalStateException("DeviceTaskDispatcher is not available")
                val completed =
                    dispatcher
                        .dispatchShellAndWait(
                            devicePublicKey = deviceKey,
                            script = step.script,
                            workingDir = prepared.workspacePath,
                        ).get()
                if (completed.status != DeviceTaskStatus.SUCCEEDED.name || completed.exitCode != 0) {
                    val detail = completed.error ?: completed.stderr ?: "exitCode=${completed.exitCode}"
                    throw IllegalStateException("Task '$taskName' failed: $detail")
                }
            }
        }
    }

    private fun releaseSlotAndWake() {
        concurrencySlots.release()
        queueLock.withLock {
            wakeCondition.signalAll()
        }
    }

    private fun findOnlineDevice(agentName: String): RegisteredDevice? =
        deviceRegistry
            ?.listAll()
            ?.firstOrNull { it.name == agentName && talonWebSocketHandler?.isOnline(it.publicKey) == true }

    private fun unwrap(ex: Throwable): Throwable {
        var current: Throwable = ex
        while ((current is CompletionException || current is ExecutionException) && current.cause != null) {
            current = current.cause!!
        }
        return current
    }

    private data class PreparedExecution(
        val devicePublicKey: String? = null,
        val workspacePath: String? = null,
    )

    private data class QueuedRun(
        val runId: String,
        val pipelineId: String,
        val script: String,
        val agentName: String?,
        val timeout: Duration,
        val queueDeadlineNanos: Long,
        val completion: CompletableFuture<PipelineRunSnapshot>,
    )

    companion object {
        const val DEFAULT_MAX_CONCURRENT_RUNS = 4
        private const val MAINTAIN_INTERVAL_MS = 100L
        val DEFAULT_QUEUE_TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
