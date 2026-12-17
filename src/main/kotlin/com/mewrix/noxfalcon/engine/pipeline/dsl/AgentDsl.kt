package com.mewrix.noxfalcon.engine.pipeline.dsl

import groovy.lang.Closure

/**
 * 流水线执行节点选择器定义。
 */
sealed interface PipelineAgent {
    /**
     * 按节点名称指定执行节点。
     *
     * @property name 目标节点名称
     */
    data class Named(
        val name: String,
    ) : PipelineAgent
}

/**
 * `agent { ... }` DSL 校验与配置提取实现。
 */
object AgentDsl {
    /**
     * 保存校验阶段解析 `agent { ... }` 闭包，验证结构合法性并提取节点配置。
     *
     * @param body `agent { ... }` 闭包
     * @return 解析得到的 [PipelineAgent]
     */
    fun check(body: Closure<*>): PipelineAgent {
        val scope = AgentScope()
        body.delegate = scope
        body.resolveStrategy = Closure.DELEGATE_FIRST
        body.call()
        return scope.agent ?: throw PipelineDslException(
            message = "'agent' block must declare 'name'",
            messageTag = "pipeline.dsl.error.agent_name_required",
        )
    }

    /**
     * `agent { ... }` 闭包内部委派作用域。
     */
    private class AgentScope {
        var agent: PipelineAgent? = null
            private set

        /**
         * 指定执行该流水线的目标节点名称。
         *
         * @param nodeName 目标节点名称
         */
        @Suppress("unused")
        fun name(nodeName: String) {
            val trimmed = nodeName.trim()
            if (trimmed.isEmpty()) {
                throw PipelineDslException(
                    message = "Agent name must not be blank",
                    messageTag = "pipeline.dsl.error.agent_name_blank",
                )
            }
            if (agent != null) {
                throw PipelineDslException(
                    message = "Duplicate 'name' declaration in 'agent'",
                    messageTag = "pipeline.dsl.error.agent_name_duplicate",
                )
            }
            agent = PipelineAgent.Named(name = trimmed)
        }
    }
}
