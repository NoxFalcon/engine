package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.device.DeviceRegistry
import com.mewrix.noxfalcon.engine.device.DeviceTaskDispatcher
import com.mewrix.noxfalcon.engine.device.DeviceTaskOutputChunkEvent
import com.mewrix.noxfalcon.engine.device.DeviceTaskStatus
import com.mewrix.noxfalcon.engine.device.DeviceWorkspaceManager
import com.mewrix.noxfalcon.engine.device.RegisteredDevice
import com.mewrix.noxfalcon.engine.device.TalonWebSocketHandler
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineAgent
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineBlockDsl
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDslException
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineStep
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.SmartLifecycle
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
    private val pipelineRunMapper: PipelineRunMapper? = null,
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
        pipelineRunMapper: PipelineRunMapper,
    ) : this(
        pipelineDsl = pipelineDsl,
        sandboxRuntime = sandboxRuntime,
        deviceRegistry = deviceRegistry,
        talonWebSocketHandler = talonWebSocketHandler,
        deviceWorkspaceManager = deviceWorkspaceManager,
        deviceTaskDispatcher = deviceTaskDispatcher,
        pipelineRunMapper = pipelineRunMapper,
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
        pipelineRunMapper = null,
        maxConcurrentRuns = maxConcurrentRuns,
    )

    init {
        require(maxConcurrentRuns > 0) { "maxConcurrentRuns must be positive" }
    }

    private val queueLock = ReentrantLock()
    private val wakeCondition = queueLock.newCondition()
    private val pendingQueue = ArrayList<QueuedRun>()
    private val runs = ConcurrentHashMap<String, PipelineRunSnapshot>()
    private val activeRuns = ConcurrentHashMap<String, ActiveRunContext>()
    private val taskIdToActiveContext = ConcurrentHashMap<String, ActiveRunContext>()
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
     * @param timeout 可选沙盒执行超时时间（默认 `null` 不限时，仅受各步骤自身 `timeout` 约束）
     * @param queueTimeout 等待离线节点上线的最大排队时间
     * @return 运行句柄 [PipelineRunHandle]
     */
    fun enqueue(
        pipelineId: String,
        script: String,
        timeout: Duration? = null,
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
        pipelineRunMapper?.insertRun(
            runId = runId,
            pipelineId = pipelineId,
            status = PipelineRunStatus.QUEUED.name,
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
        persistTerminalRun(cancelled)
        removed.completion.complete(cancelled)
        return true
    }

    /**
     * 取消排队中或正在执行中的流水线运行；若运行已处于终态则直接返回当前快照。
     *
     * @param runId 运行唯一标识
     * @return 取消后或当前终态的运行快照；运行不存在时返回 `null`
     */
    fun cancelRun(runId: String): PipelineRunSnapshot? {
        if (cancelQueued(runId)) {
            return getRun(runId)
        }
        val active = activeRuns[runId]
        if (active != null) {
            if (active.cancelled.compareAndSet(false, true)) {
                active.currentDeviceTaskId.get()?.let { taskId ->
                    deviceTaskDispatcher?.cancelTask(taskId)
                }
            }
            val current = runs[runId] ?: getRun(runId) ?: return null
            val cancelled =
                current.copy(
                    status = PipelineRunStatus.CANCELLED,
                    errorMessage = "Cancelled by user",
                    finishedAt = current.finishedAt ?: Instant.now().epochSecond,
                )
            runs[runId] = cancelled
            persistTerminalRun(cancelled)
            return cancelled
        }
        return getRun(runId)
    }

    /**
     * 按运行 ID 查询当前运行快照（优先从持久化存储读取）。
     *
     * @param runId 运行唯一标识
     * @return 运行快照，不存在时返回 `null`
     */
    fun getRun(runId: String): PipelineRunSnapshot? = pipelineRunMapper?.findRunById(runId)?.toSnapshot() ?: runs[runId]

    /**
     * 按提交顺序倒序查询指定流水线的运行快照列表（优先从持久化存储读取）。
     *
     * @param pipelineId 流水线唯一标识
     * @return 运行快照列表
     */
    fun listRuns(pipelineId: String): List<PipelineRunSnapshot> =
        pipelineRunMapper?.listRunsByPipelineId(pipelineId)?.map { it.toSnapshot() }
            ?: runs.values
                .filter { it.pipelineId == pipelineId }
                .sortedByDescending { sequenceOrder[it.runId] ?: 0L }

    /**
     * 跨流水线按提交顺序倒序查询最近运行快照列表。
     *
     * @param limit 最大返回条数（限制在 1 到 100 之间）
     * @return 最近运行快照列表
     */
    fun listRecentRuns(limit: Int = 20): List<PipelineRunSnapshot> {
        val bounded = limit.coerceIn(1, 100)
        return pipelineRunMapper?.listRecentRuns(bounded)?.map { it.toSnapshot() }
            ?: runs.values
                .sortedByDescending { sequenceOrder[it.runId] ?: 0L }
                .take(bounded)
    }

    /**
     * 查询指定运行下的任务步骤执行记录列表（运行中的步骤自动叠加内存实时输出流）。
     *
     * @param runId 运行唯一标识
     * @return 任务步骤记录列表
     */
    fun listTaskRuns(runId: String): List<PipelineTaskRunRecord> {
        val records = pipelineRunMapper?.listTaskRunsByRunId(runId) ?: return emptyList()
        val active = activeRuns[runId] ?: return records
        val activeTaskRunId = active.currentTaskRunId.get() ?: return records
        val liveStdout = active.stdoutSnapshot()
        val liveStderr = active.stderrSnapshot()
        if (liveStdout == null && liveStderr == null) {
            return records
        }
        return records.map { record ->
            if (record.id == activeTaskRunId && record.status == PipelineRunStatus.RUNNING.name) {
                record.copy(
                    stdout = liveStdout ?: record.stdout,
                    stderr = liveStderr ?: record.stderr,
                )
            } else {
                record
            }
        }
    }

    /**
     * 接收设备任务实时输出块并缓存到运行中步骤的内存日志缓冲区。
     *
     * @param event 设备任务增量输出事件
     */
    @EventListener
    fun onDeviceTaskOutputChunk(event: DeviceTaskOutputChunkEvent) {
        taskIdToActiveContext[event.taskId]?.appendOutput(event.stream, event.data)
    }

    /**
     * 应用启动后将上次停机遗留的 `QUEUED` / `RUNNING` 运行记录标记为 `FAILED`。
     */
    @EventListener(ApplicationReadyEvent::class)
    fun recoverIncompleteRuns() {
        val mapper = pipelineRunMapper ?: return
        val updated =
            mapper.failIncompleteRuns(
                error = "Engine restarted while run was in progress",
                finishedAt = Instant.now().epochSecond,
            )
        if (updated > 0) {
            logger.warn("Marked {} incomplete pipeline runs as FAILED on startup", updated)
        }
    }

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
            persistTerminalRun(cancelled)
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
        pipelineRunMapper?.markRunStarted(runId = item.runId, startedAt = startedAt)

        val activeContext = ActiveRunContext(completionFuture = item.completion)
        activeRuns[item.runId] = activeContext

        try {
            val preparationFuture: CompletableFuture<PreparedExecution> =
                if (targetDevice != null && deviceWorkspaceManager != null) {
                    deviceWorkspaceManager
                        .prepareWorkspace(
                            targetDevice.publicKey,
                            item.pipelineId,
                            item.timeout ?: PipelineSandboxRuntime.DEFAULT_TIMEOUT,
                        ).thenApply { workspacePath ->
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
                    if (activeContext.cancelled.get()) {
                        throw CancellationException("Cancelled by user")
                    }
                    val stepCounter = AtomicInteger(0)
                    val context =
                        PipelineBlockDsl.runtimeContext { taskName, step ->
                            executePipelineStep(
                                runId = item.runId,
                                activeContext = activeContext,
                                stepIndex = stepCounter.incrementAndGet(),
                                prepared = prepared,
                                taskName = taskName,
                                step = step,
                            )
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
                    activeRuns.remove(item.runId)
                    releaseSlotAndWake()
                    val cause = ex?.let(::unwrap)
                    val resolved =
                        if (activeContext.cancelled.get() || cause is CancellationException) {
                            runs[item.runId]!!.copy(
                                status = PipelineRunStatus.CANCELLED,
                                errorMessage = "Cancelled by user",
                                finishedAt = runs[item.runId]?.finishedAt ?: Instant.now().epochSecond,
                            )
                        } else if (cause != null) {
                            runs[item.runId]!!.copy(
                                status = PipelineRunStatus.FAILED,
                                errorMessage = cause.message ?: cause::class.simpleName,
                                finishedAt = Instant.now().epochSecond,
                            )
                        } else {
                            finalSnapshot
                        }
                    runs[item.runId] = resolved
                    persistTerminalRun(resolved)
                    item.completion.complete(resolved)
                }
        } catch (ex: Throwable) {
            activeRuns.remove(item.runId)
            releaseSlotAndWake()
            val failedSnapshot =
                runs[item.runId]!!.copy(
                    status = PipelineRunStatus.FAILED,
                    errorMessage = ex.message ?: ex::class.simpleName,
                    finishedAt = Instant.now().epochSecond,
                )
            runs[item.runId] = failedSnapshot
            persistTerminalRun(failedSnapshot)
            item.completion.complete(failedSnapshot)
        }
    }

    private fun executePipelineStep(
        runId: String,
        activeContext: ActiveRunContext,
        stepIndex: Int,
        prepared: PreparedExecution,
        taskName: String,
        step: PipelineStep,
    ) {
        if (activeContext.cancelled.get()) {
            throw CancellationException("Cancelled by user")
        }
        when (step) {
            is PipelineStep.Shell -> {
                val taskRunId = UUID.randomUUID().toString()
                val startedAt = Instant.now().epochSecond
                pipelineRunMapper?.insertTaskRun(
                    id = taskRunId,
                    runId = runId,
                    taskName = taskName,
                    stepIndex = stepIndex,
                    script = step.script,
                    status = PipelineRunStatus.RUNNING.name,
                    startedAt = startedAt,
                )
                try {
                    activeContext.resetOutput()
                    activeContext.currentTaskRunId.set(taskRunId)
                    val deviceKey =
                        prepared.devicePublicKey
                            ?: throw PipelineDslException(
                                message = "Pipeline must declare 'agent' to execute 'sh' steps",
                                messageTag = "pipeline.dsl.error.agent_required_for_sh",
                            )
                    val dispatcher =
                        deviceTaskDispatcher
                            ?: throw IllegalStateException("DeviceTaskDispatcher is not available")
                    val effectiveScript = prependEnv(step.script, step.env, prepared.workspacePath)
                    val completed =
                        dispatcher
                            .dispatchShellAndWait(
                                devicePublicKey = deviceKey,
                                script = effectiveScript,
                                timeoutSeconds = step.timeoutSeconds ?: DeviceTaskDispatcher.DEFAULT_TIMEOUT_SECONDS,
                                workingDir = prepared.workspacePath,
                                onDispatched = { dispatched ->
                                    activeContext.currentDeviceTaskId.set(dispatched.taskId)
                                    taskIdToActiveContext[dispatched.taskId] = activeContext
                                    if (activeContext.cancelled.get()) {
                                        dispatcher.cancelTask(dispatched.taskId)
                                    }
                                },
                            ).get()
                    activeContext.currentDeviceTaskId.getAndSet(null)?.let { taskIdToActiveContext.remove(it) }
                    activeContext.currentTaskRunId.set(null)
                    if (completed.status == DeviceTaskStatus.CANCELLED.name || activeContext.cancelled.get()) {
                        pipelineRunMapper?.completeTaskRun(
                            id = taskRunId,
                            deviceTaskId = completed.taskId,
                            status = DeviceTaskStatus.CANCELLED.name,
                            exitCode = completed.exitCode,
                            stdout = completed.stdout,
                            stderr = completed.stderr,
                            errorMessage = completed.error ?: "Cancelled by user",
                            finishedAt = completed.finishedAt ?: Instant.now().epochSecond,
                        )
                        throw CancellationException("Cancelled by user")
                    }
                    val succeeded = completed.status == DeviceTaskStatus.SUCCEEDED.name && completed.exitCode == 0
                    val detail =
                        if (!succeeded) {
                            completed.error ?: completed.stderr ?: "exitCode=${completed.exitCode}"
                        } else {
                            completed.error
                        }
                    pipelineRunMapper?.completeTaskRun(
                        id = taskRunId,
                        deviceTaskId = completed.taskId,
                        status = completed.status,
                        exitCode = completed.exitCode,
                        stdout = completed.stdout,
                        stderr = completed.stderr,
                        errorMessage = detail,
                        finishedAt = completed.finishedAt ?: Instant.now().epochSecond,
                    )
                    if (!succeeded) {
                        throw IllegalStateException("Task '$taskName' failed: $detail")
                    }
                } catch (ex: Throwable) {
                    activeContext.currentDeviceTaskId.getAndSet(null)?.let { taskIdToActiveContext.remove(it) }
                    activeContext.currentTaskRunId.set(null)
                    val cause = unwrap(ex)
                    if (cause !is CancellationException &&
                        (
                            cause !is IllegalStateException ||
                                cause.message?.startsWith("Task '$taskName' failed:") != true
                        )
                    ) {
                        pipelineRunMapper?.completeTaskRun(
                            id = taskRunId,
                            deviceTaskId = null,
                            status = DeviceTaskStatus.FAILED.name,
                            exitCode = null,
                            stdout = null,
                            stderr = null,
                            errorMessage = cause.message ?: cause::class.simpleName,
                            finishedAt = Instant.now().epochSecond,
                        )
                    }
                    throw ex
                }
            }
        }
    }

    private fun persistTerminalRun(snapshot: PipelineRunSnapshot) {
        pipelineRunMapper?.completeRun(
            runId = snapshot.runId,
            status = snapshot.status.name,
            devicePublicKey = snapshot.devicePublicKey,
            workspacePath = snapshot.workspacePath,
            errorMessage = snapshot.errorMessage,
            durationMs = snapshot.durationMs,
            finishedAt = snapshot.finishedAt ?: Instant.now().epochSecond,
        )
    }

    private fun PipelineRunRecord.toSnapshot(): PipelineRunSnapshot =
        PipelineRunSnapshot(
            runId = runId,
            pipelineId = pipelineId,
            status = PipelineRunStatus.valueOf(status),
            devicePublicKey = devicePublicKey,
            workspacePath = workspacePath,
            errorMessage = errorMessage,
            durationMs = durationMs,
            queuedAt = queuedAt,
            startedAt = startedAt,
            finishedAt = finishedAt,
        )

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

    private class ActiveRunContext(
        val completionFuture: CompletableFuture<PipelineRunSnapshot>,
    ) {
        val cancelled = AtomicBoolean(false)
        val currentDeviceTaskId = AtomicReference<String?>(null)
        val currentTaskRunId = AtomicReference<String?>(null)
        private val stdoutBuffer = StringBuilder()
        private val stderrBuffer = StringBuilder()

        fun resetOutput() {
            synchronized(stdoutBuffer) { stdoutBuffer.setLength(0) }
            synchronized(stderrBuffer) { stderrBuffer.setLength(0) }
        }

        fun appendOutput(
            stream: String,
            data: String,
        ) {
            val target = if (stream == "stderr") stderrBuffer else stdoutBuffer
            synchronized(target) {
                if (target.length < MAX_LIVE_LOG_CHARS) {
                    val remaining = MAX_LIVE_LOG_CHARS - target.length
                    target.append(if (data.length <= remaining) data else data.substring(0, remaining))
                }
            }
        }

        fun stdoutSnapshot(): String? =
            synchronized(stdoutBuffer) { if (stdoutBuffer.isEmpty()) null else stdoutBuffer.toString() }

        fun stderrSnapshot(): String? =
            synchronized(stderrBuffer) { if (stderrBuffer.isEmpty()) null else stderrBuffer.toString() }
    }

    private fun prependEnv(
        script: String,
        env: Map<String, String>,
        workspacePath: String?,
    ): String {
        if (env.isEmpty()) {
            return script
        }
        val isWindows =
            workspacePath?.let { it.contains('\\') || (it.length >= 2 && it[1] == ':') } == true
        val prefix =
            env.entries.joinToString(separator = "\n") { (key, value) ->
                if (isWindows) {
                    val escaped = value.replace("'", "''")
                    "\$env:$key = '$escaped'"
                } else {
                    val escaped = value.replace("'", "'\\''")
                    "export $key='$escaped'"
                }
            }
        return "$prefix\n$script"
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
        val timeout: Duration?,
        val queueDeadlineNanos: Long,
        val completion: CompletableFuture<PipelineRunSnapshot>,
    )

    companion object {
        private val logger = LoggerFactory.getLogger(PipelineScheduler::class.java)
        const val DEFAULT_MAX_CONCURRENT_RUNS = 4
        private const val MAINTAIN_INTERVAL_MS = 100L
        private const val MAX_LIVE_LOG_CHARS = 512 * 1024
        val DEFAULT_QUEUE_TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
