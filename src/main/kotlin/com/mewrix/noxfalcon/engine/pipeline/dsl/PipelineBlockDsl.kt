package com.mewrix.noxfalcon.engine.pipeline.dsl

import groovy.lang.Binding
import groovy.lang.Closure

/**
 * 流水线顶层 `pipeline { ... }` DSL 保存期校验上下文构建器。
 */
object PipelineBlockDsl {
    /**
     * 构建保存期静态配置解析与结构校验上下文（仅校验并提取配置，不执行设备动作）。
     *
     * @return 保存期 [PipelineDslContext]
     */
    fun checkContext(): PipelineDslContext = PipelineDslContext()
}

/**
 * 流水线 DSL 绑定上下文，承载注入到 Groovy 脚本的 [Binding] 与配置提取入口。
 */
class PipelineDslContext {
    private var pipelineScope: PipelineScope? = null

    val binding: Binding =
        Binding().apply {
            setVariable(
                PipelineDslSymbol.PIPELINE.keyword,
                object : Closure<PipelineDefinition>(this) {
                    /**
                     * 响应脚本顶层 `pipeline { ... }` 调用并委派校验配置。
                     *
                     * @param body `pipeline` 块闭包
                     * @return 采集得到的 [PipelineDefinition]
                     */
                    @Suppress("unused")
                    fun doCall(body: Closure<*>): PipelineDefinition {
                        if (pipelineScope != null) {
                            throw PipelineDslException(
                                message = "Duplicate 'pipeline' block in script",
                                messageTag = "pipeline.dsl.error.pipeline_duplicate",
                            )
                        }
                        val scope = PipelineScope()
                        pipelineScope = scope
                        body.delegate = scope
                        body.resolveStrategy = Closure.DELEGATE_FIRST
                        body.call()
                        return scope.toDefinition()
                    }
                },
            )
        }

    /**
     * 读取脚本执行后采集到的流水线配置定义。
     *
     * @return 流水线定义对象
     */
    fun definition(): PipelineDefinition =
        pipelineScope?.toDefinition()
            ?: throw PipelineDslException(
                message = "Script must declare a 'pipeline { ... }' block",
                messageTag = "pipeline.dsl.error.pipeline_required",
            )

    /**
     * `pipeline { ... }` 闭包内部委派作用域。
     */
    private class PipelineScope {
        private var agent: PipelineAgent? = null

        /**
         * 校验并提取 `agent { ... }` 块配置，拦截重复声明。
         *
         * @param body `agent { ... }` 闭包
         */
        @Suppress("unused")
        fun agent(body: Closure<*>) {
            if (agent != null) {
                throw PipelineDslException(
                    message = "Duplicate 'agent' block in pipeline",
                    messageTag = "pipeline.dsl.error.agent_duplicate",
                )
            }
            agent = AgentDsl.check(body)
        }

        /**
         * 组装当前采集到的流水线定义。
         *
         * @return [PipelineDefinition]
         */
        fun toDefinition(): PipelineDefinition = PipelineDefinition(agent = agent)
    }
}
