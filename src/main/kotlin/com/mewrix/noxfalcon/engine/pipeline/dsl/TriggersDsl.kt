package com.mewrix.noxfalcon.engine.pipeline.dsl

import groovy.lang.Closure
import org.springframework.scheduling.support.CronExpression

/**
 * 流水线触发器配置定义。
 */
sealed interface PipelineTrigger {
    /**
     * 显式手动触发配置。
     */
    data object Manual : PipelineTrigger

    /**
     * Cron 定时触发配置。
     *
     * @property expression 原始 Cron 表达式（支持 5 段标准 Unix 格式与 6 段 Spring 格式）
     */
    data class Cron(
        val expression: String,
    ) : PipelineTrigger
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
     * 将 5 段标准 Cron 表达式或 6 段 Spring Cron 表达式解析为 [CronExpression]。
     *
     * @param expression Cron 表达式字符串
     * @return 解析后的 [CronExpression]
     */
    fun parseCronExpression(expression: String): CronExpression {
        val trimmed = expression.trim()
        val fields = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val normalized = if (fields.size == 5) "0 $trimmed" else trimmed
        return CronExpression.parse(normalized)
    }

    /**
     * `triggers { ... }` 闭包内部委派作用域。
     */
    private class TriggersScope {
        val triggers = mutableListOf<PipelineTrigger>()
        private var hasManual = false
        private var hasCron = false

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

        /**
         * 声明按 Cron 表达式定时触发流水线，同一 `triggers` 块内仅允许声明一次。
         *
         * @param expression 5 段或 6 段 Cron 表达式
         */
        @Suppress("unused")
        fun cron(expression: String) {
            if (hasCron) {
                throw PipelineDslException(
                    message = "Duplicate 'cron' trigger declaration",
                    messageTag = "pipeline.dsl.error.trigger_cron_duplicate",
                )
            }
            val trimmed = expression.trim()
            if (trimmed.isEmpty()) {
                throw PipelineDslException(
                    message = "Cron expression must not be blank",
                    messageTag = "pipeline.dsl.error.trigger_cron_blank",
                )
            }
            try {
                parseCronExpression(trimmed)
            } catch (ex: IllegalArgumentException) {
                throw PipelineDslException(
                    message = "Invalid cron expression '$trimmed': ${ex.message}",
                    messageTag = "pipeline.dsl.error.trigger_cron_invalid",
                    messageArgs = listOf(trimmed),
                )
            }
            hasCron = true
            triggers.add(PipelineTrigger.Cron(trimmed))
        }
    }
}
