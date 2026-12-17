package com.mewrix.noxfalcon.engine.pipeline.dsl

import groovy.lang.Closure

/**
 * 流水线任务节点定义。
 *
 * @property name 任务名称（同一流水线内唯一）
 */
data class PipelineTask(
    val name: String,
)

/**
 * `tasks { ... }` DSL 校验与任务列表提取实现。
 */
object TasksDsl {
    /**
     * 保存校验阶段解析 `tasks { ... }` 闭包，验证任务结构合法性并提取任务定义列表。
     *
     * @param body `tasks { ... }` 闭包
     * @return 解析得到的 [PipelineTask] 列表
     */
    fun check(body: Closure<*>): List<PipelineTask> {
        val scope = TasksScope()
        body.delegate = scope
        body.resolveStrategy = Closure.DELEGATE_FIRST
        body.call()
        if (scope.tasks.isEmpty()) {
            throw PipelineDslException(
                message = "'tasks' block must declare at least one task",
                messageTag = "pipeline.dsl.error.tasks_empty",
            )
        }
        return scope.tasks.toList()
    }

    /**
     * `tasks { ... }` 闭包内部委派作用域。
     */
    private class TasksScope {
        val tasks = mutableListOf<PipelineTask>()
        private val seenNames = mutableSetOf<String>()

        /**
         * 声明单个流水线任务块。
         *
         * @param taskName 任务名称
         * @param body `task` 块闭包
         */
        @Suppress("unused")
        fun task(
            taskName: String,
            body: Closure<*>,
        ) {
            val trimmed = taskName.trim()
            if (trimmed.isEmpty()) {
                throw PipelineDslException(
                    message = "Task name must not be blank",
                    messageTag = "pipeline.dsl.error.task_name_blank",
                )
            }
            if (!seenNames.add(trimmed)) {
                throw PipelineDslException(
                    message = "Duplicate task name '$trimmed' in 'tasks'",
                    messageTag = "pipeline.dsl.error.task_name_duplicate",
                    messageArgs = listOf(trimmed),
                )
            }
            val taskScope = TaskScope()
            body.delegate = taskScope
            body.resolveStrategy = Closure.DELEGATE_FIRST
            body.call()
            tasks.add(PipelineTask(name = trimmed))
        }
    }

    /**
     * `task(...) { ... }` 闭包内部委派作用域（当前仅作为空壳结构占位）。
     */
    private class TaskScope
}
