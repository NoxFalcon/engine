package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineBlockDsl
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 流水线运行任务状态。
 */
enum class PipelineRunStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    TIMED_OUT,
}

/**
 * 流水线单次运行快照。
 *
 * @property runId 运行唯一标识
 * @property pipelineId 所属流水线 ID
 * @property status 当前运行状态
 * @property errorMessage 错误描述（失败或超时时非空）
 * @property durationMs 执行耗时（毫秒，未结束时为 `null`）
 * @property queuedAt 入队时间（Unix 秒）
 * @property startedAt 开始执行时间（Unix 秒）
 * @property finishedAt 完成时间（Unix 秒）
 */
data class PipelineRunSnapshot(
    val runId: String,
    val pipelineId: String,
    val status: PipelineRunStatus,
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
 * 简易内存队列流水线调度器，维护待调度队列与最大并发槽位并委派 [PipelineSandboxRuntime] 执行。
 */
@Component
class PipelineScheduler(
    private val sandboxRuntime: PipelineSandboxRuntime,
    maxConcurrentRuns: Int,
) : SmartLifecycle {
    @Autowired
    constructor(sandboxRuntime: PipelineSandboxRuntime) : this(sandboxRuntime, DEFAULT_MAX_CONCURRENT_RUNS)

    init {
        require(maxConcurrentRuns > 0) { "maxConcurrentRuns must be positive" }
    }

    private val queue = LinkedBlockingQueue<QueuedRun>()
    private val runs = ConcurrentHashMap<String, PipelineRunSnapshot>()
    private val concurrencySlots = Semaphore(maxConcurrentRuns)
    private val lifecycleRunning = AtomicBoolean(false)

    @Volatile
    private var dispatcherThread: Thread? = null

    /**
     * 将流水线运行请求加入等待队列，由调度线程按并发槽位派发执行。
     *
     * @param pipelineId 流水线唯一标识
     * @param script Groovy 流水线脚本文本
     * @param timeout 单次运行超时时间
     * @return 运行句柄 [PipelineRunHandle]
     */
    fun enqueue(
        pipelineId: String,
        script: String,
        timeout: Duration = PipelineSandboxRuntime.DEFAULT_TIMEOUT,
    ): PipelineRunHandle {
        val runId = UUID.randomUUID().toString()
        val now = Instant.now().epochSecond
        val initial =
            PipelineRunSnapshot(
                runId = runId,
                pipelineId = pipelineId,
                status = PipelineRunStatus.QUEUED,
                queuedAt = now,
            )
        runs[runId] = initial
        val completion = CompletableFuture<PipelineRunSnapshot>()
        queue.offer(
            QueuedRun(
                runId = runId,
                pipelineId = pipelineId,
                script = script,
                timeout = timeout,
                completion = completion,
            ),
        )
        return PipelineRunHandle(runId = runId, completion = completion)
    }

    /**
     * 按运行 ID 查询当前内存态运行快照。
     *
     * @param runId 运行唯一标识
     * @return 运行快照，不存在时返回 `null`
     */
    fun getRun(runId: String): PipelineRunSnapshot? = runs[runId]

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
     * 停止调度循环并中断等待中的调度线程。
     */
    override fun stop() {
        if (!lifecycleRunning.compareAndSet(true, false)) {
            return
        }
        dispatcherThread?.interrupt()
        dispatcherThread = null
    }

    override fun isRunning(): Boolean = lifecycleRunning.get()

    private fun dispatchLoop() {
        while (lifecycleRunning.get()) {
            try {
                val item = queue.take()
                concurrencySlots.acquire()
                dispatch(item)
            } catch (_: InterruptedException) {
                if (!lifecycleRunning.get()) {
                    return
                }
            }
        }
    }

    private fun dispatch(item: QueuedRun) {
        val startedAt = Instant.now().epochSecond
        runs.computeIfPresent(item.runId) { _, current ->
            current.copy(status = PipelineRunStatus.RUNNING, startedAt = startedAt)
        }

        val context = PipelineBlockDsl.checkContext()
        try {
            sandboxRuntime
                .executeAsync(item.script, context.binding, item.timeout)
                .whenComplete { result, ex ->
                    concurrencySlots.release()
                    val finishedAt = Instant.now().epochSecond
                    val finalSnapshot =
                        if (ex != null) {
                            val current = runs[item.runId]!!
                            current.copy(
                                status = PipelineRunStatus.FAILED,
                                errorMessage = ex.message ?: ex::class.simpleName,
                                finishedAt = finishedAt,
                            )
                        } else {
                            val status =
                                when (result.status) {
                                    SandboxExecutionStatus.SUCCEEDED -> PipelineRunStatus.SUCCEEDED
                                    SandboxExecutionStatus.FAILED -> PipelineRunStatus.FAILED
                                    SandboxExecutionStatus.TIMED_OUT -> PipelineRunStatus.TIMED_OUT
                                }
                            val current = runs[item.runId]!!
                            current.copy(
                                status = status,
                                errorMessage = result.errorMessage,
                                durationMs = result.durationMs,
                                finishedAt = finishedAt,
                            )
                        }
                    runs[item.runId] = finalSnapshot
                    item.completion.complete(finalSnapshot)
                }
        } catch (ex: Throwable) {
            concurrencySlots.release()
            val finishedAt = Instant.now().epochSecond
            val failedSnapshot =
                runs[item.runId]!!.copy(
                    status = PipelineRunStatus.FAILED,
                    errorMessage = ex.message ?: ex::class.simpleName,
                    finishedAt = finishedAt,
                )
            runs[item.runId] = failedSnapshot
            item.completion.complete(failedSnapshot)
        }
    }

    private data class QueuedRun(
        val runId: String,
        val pipelineId: String,
        val script: String,
        val timeout: Duration,
        val completion: CompletableFuture<PipelineRunSnapshot>,
    )

    companion object {
        const val DEFAULT_MAX_CONCURRENT_RUNS = 4
    }
}
