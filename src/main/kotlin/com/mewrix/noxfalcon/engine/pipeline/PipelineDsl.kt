package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineBlockDsl
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDefinition
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDslException
import org.springframework.stereotype.Component
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 流水线外部 `pipeline { ... }` DSL 校验器，基于 [GroovyRuntime] 沙箱与委派模式执行保存期语法校验与配置提取。
 */
@Component
class PipelineDsl(
    private val runtime: GroovyRuntime,
) {
    /**
     * 保存期语法校验与配置提取：在沙箱虚拟线程中以只采集配置、不触发执行动作的校验委派运行脚本。
     *
     * @param scriptText Groovy 流水线脚本文本
     * @return 解析得到的 [PipelineDefinition]
     */
    fun validateForSave(scriptText: String): PipelineDefinition {
        val context = PipelineBlockDsl.checkContext()
        val future = runtime.submit(scriptText, context.binding)
        try {
            future.get(VALIDATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (ex: TimeoutException) {
            future.cancel(true)
            throw PipelineDslException(
                message = "Timed out while validating pipeline script",
                cause = ex,
                messageTag = "pipeline.dsl.error.timeout",
            )
        } catch (ex: ExecutionException) {
            val cause = ex.cause ?: ex
            when (cause) {
                is GroovyCompileException -> throw cause
                is PipelineDslException -> throw cause
                else -> throw PipelineDslException("Invalid pipeline script: ${cause.message}", cause)
            }
        }
        return context.definition()
    }

    companion object {
        private const val VALIDATE_TIMEOUT_SECONDS = 2L
    }
}
