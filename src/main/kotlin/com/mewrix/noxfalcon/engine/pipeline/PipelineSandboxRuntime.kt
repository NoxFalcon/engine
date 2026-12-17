package com.mewrix.noxfalcon.engine.pipeline

import groovy.lang.Binding
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 沙盒脚本执行状态。
 */
enum class SandboxExecutionStatus {
    SUCCEEDED,
    FAILED,
    TIMED_OUT,
}

/**
 * 沙盒脚本执行结果。
 *
 * @property status 执行状态
 * @property value 脚本返回值（仅成功时可能非空）
 * @property errorMessage 错误描述（仅失败或超时时非空）
 * @property durationMs 执行耗时（毫秒）
 */
data class SandboxExecutionResult(
    val status: SandboxExecutionStatus,
    val value: Any? = null,
    val errorMessage: String? = null,
    val durationMs: Long,
)

/**
 * 流水线沙盒运行时，基于 [GroovyRuntime] 虚拟线程与 [GroovyCompiler] AST 白名单提供带超时隔离的受控脚本执行能力。
 */
@Component
class PipelineSandboxRuntime(
    private val runtime: GroovyRuntime,
) {
    /**
     * 同步在沙盒中执行 Groovy 脚本并等待结果；传入 [timeout] 时受超时保护，默认不限制总时长。
     *
     * @param scriptText Groovy 脚本文本
     * @param binding 注入脚本上下文的绑定对象
     * @param timeout 可选最大允许执行时间（默认 `null` 不限时）
     * @return 结构化执行结果 [SandboxExecutionResult]
     */
    fun execute(
        scriptText: String,
        binding: Binding = Binding(),
        timeout: Duration? = null,
    ): SandboxExecutionResult = executeAsync(scriptText, binding, timeout).get()

    /**
     * 异步在虚拟线程沙盒中执行 Groovy 脚本；传入 [timeout] 时在超时后自动中断任务，默认不限制总时长。
     *
     * @param scriptText Groovy 脚本文本
     * @param binding 注入脚本上下文的绑定对象
     * @param timeout 可选最大允许执行时间（默认 `null` 不限时）
     * @return 承载 [SandboxExecutionResult] 的 [CompletableFuture]
     */
    fun executeAsync(
        scriptText: String,
        binding: Binding = Binding(),
        timeout: Duration? = null,
    ): CompletableFuture<SandboxExecutionResult> {
        val startedNanos = System.nanoTime()
        val taskFuture = runtime.submit(scriptText, binding)
        val boundedFuture =
            if (timeout != null) {
                taskFuture.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
            } else {
                taskFuture
            }
        return boundedFuture
            .handle { value, ex ->
                val durationMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
                if (ex == null) {
                    SandboxExecutionResult(
                        status = SandboxExecutionStatus.SUCCEEDED,
                        value = value,
                        durationMs = durationMs,
                    )
                } else {
                    val cause = unwrap(ex)
                    if (cause is TimeoutException) {
                        taskFuture.cancel(true)
                        SandboxExecutionResult(
                            status = SandboxExecutionStatus.TIMED_OUT,
                            errorMessage = "Sandbox execution timed out after ${timeout?.toMillis()}ms",
                            durationMs = durationMs,
                        )
                    } else {
                        SandboxExecutionResult(
                            status = SandboxExecutionStatus.FAILED,
                            errorMessage = cause.message ?: cause::class.simpleName,
                            durationMs = durationMs,
                        )
                    }
                }
            }
    }

    private fun unwrap(ex: Throwable): Throwable {
        var current: Throwable = ex
        while ((current is CompletionException || current is ExecutionException) && current.cause != null) {
            current = current.cause!!
        }
        return current
    }

    companion object {
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
