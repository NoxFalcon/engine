package com.mewrix.noxfalcon.engine.pipeline.dsl

import groovy.lang.Closure

/**
 * 流水线触发器配置定义。
 */
sealed interface PipelineTrigger {
    /**
     * 显式手动触发配置。
     */
    data object Manual : PipelineTrigger
}

/**
 * `triggers { ... }` DSL 校验与配置提取实现。
 */
object TriggersDsl {
    /**
     * 保存校验阶段解析 `triggers { ... }` 闭包，验证结构合法性并提取触发器配置。
     *
     * @param body `triggers { ... }` 闭包
     * @return 解析得到的 [PipelineTrigger] 列表
     */
    fun check(body: Closure<*>): List<PipelineTrigger> {
        val scope = TriggersScope()
        body.delegate = scope
        body.resolveStrategy = Closure.DELEGATE_FIRST
        body.call()
        if (scope.triggers.isEmpty()) {
            throw PipelineDslException(
                message = "'triggers' block must declare at least one trigger",
                messageTag = "pipeline.dsl.error.triggers_empty",
            )
        }
        return scope.triggers.toList()
    }

    /**
     * `triggers { ... }` 闭包内部委派作用域。
     */
    private class TriggersScope {
        val triggers = mutableListOf<PipelineTrigger>()
        private var hasManual = false

        /**
         * 声明允许手动触发流水线，同一 `triggers` 块内仅允许声明一次。
         */
        @Suppress("unused")
        fun manual() {
            if (hasManual) {
                throw PipelineDslException(
                    message = "Duplicate 'manual' trigger declaration",
                    messageTag = "pipeline.dsl.error.trigger_manual_duplicate",
                )
            }
            hasManual = true
            triggers.add(PipelineTrigger.Manual)
        }
    }
}
