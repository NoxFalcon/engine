package com.mewrix.noxfalcon.engine.pipeline.dsl

import groovy.lang.Closure

/**
 * 流水线任务内部可执行步骤定义。
 */
sealed interface PipelineStep {
    /**
     * 在目标节点工作目录下执行 Shell 脚本。
     *
     * @property script Shell 脚本内容
     */
    data class Shell(
        val script: String,
    ) : PipelineStep
}

/**
 * 流水线任务节点定义。
 *
 * @property name 任务名称（同一流水线内唯一）
 * @property steps 任务内部声明的执行步骤列表
 */
data class PipelineTask(
    val name: String,
    val steps: List<PipelineStep> = emptyList(),
)

/**
 * `tasks { ... }` DSL 统一实现，在同文件内提供保存校验（[check]）与运行期执行（[runtime]）入口。
 */
object TasksDsl {
    /**
     * 保存校验阶段解析 `tasks { ... }` 闭包，验证任务与步骤结构合法性但不执行实际命令。
     *
     * @param body `tasks { ... }` 闭包
     * @return 解析得到的 [PipelineTask] 列表
     */
    fun check(body: Closure<*>): List<PipelineTask> = evaluate(body, stepExecutor = null)

    /**
     * 运行期阶段执行 `tasks { ... }` 闭包，并通过 [stepExecutor] 按序执行各步骤。
     *
     * @param body `tasks { ... }` 闭包
     * @param stepExecutor 步骤执行回调
     * @return 执行完成的 [PipelineTask] 列表
     */
    fun runtime(
        body: Closure<*>,
        stepExecutor: (taskName: String, step: PipelineStep) -> Unit,
    ): List<PipelineTask> = evaluate(body, stepExecutor = stepExecutor)

    private fun evaluate(
        body: Closure<*>,
        stepExecutor: ((taskName: String, step: PipelineStep) -> Unit)?,
    ): List<PipelineTask> {
        val scope = TasksScope(stepExecutor)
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
    private class TasksScope(
        private val stepExecutor: ((taskName: String, step: PipelineStep) -> Unit)?,
    ) {
        val tasks = mutableListOf<PipelineTask>()
        private val seenNames = mutableSetOf<String>()

        /**
         * 声明或执行单个流水线任务块。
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
            val taskScope = TaskScope(trimmed, stepExecutor)
            body.delegate = taskScope
            body.resolveStrategy = Closure.DELEGATE_FIRST
            body.call()
            tasks.add(PipelineTask(name = trimmed, steps = taskScope.steps.toList()))
        }
    }

    /**
     * `task(...) { ... }` 闭包内部委派作用域，支持 `sh` 等步骤指令。
     */
    private class TaskScope(
        private val taskName: String,
        private val stepExecutor: ((taskName: String, step: PipelineStep) -> Unit)?,
    ) {
        val steps = mutableListOf<PipelineStep>()

        /**
         * 声明并在运行期执行 Shell 命令步骤。
         *
         * @param script Shell 脚本内容
         */
        @Suppress("unused")
        fun sh(script: String) {
            if (script.trim().isEmpty()) {
                throw PipelineDslException(
                    message = "Shell script must not be blank",
                    messageTag = "pipeline.dsl.error.task_sh_blank",
                )
            }
            val step = PipelineStep.Shell(script = script)
            steps.add(step)
            stepExecutor?.invoke(taskName, step)
        }
    }
}
