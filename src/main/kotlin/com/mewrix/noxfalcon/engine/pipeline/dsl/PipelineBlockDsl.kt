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
    fun checkContext(): PipelineDslContext = PipelineDslContext(stepExecutor = null)

    /**
     * 构建运行期 DSL 上下文，通过 [stepExecutor] 在执行期间派发 `sh` 等步骤指令。
     *
     * @param stepExecutor 任务步骤执行回调
     * @return 运行期 [PipelineDslContext]
     */
    fun runtimeContext(stepExecutor: (taskName: String, step: PipelineStep) -> Unit): PipelineDslContext =
        PipelineDslContext(stepExecutor = stepExecutor)
}

/**
 * 流水线 DSL 绑定上下文，承载注入到 Groovy 脚本的 [Binding] 与配置提取入口。
 */
class PipelineDslContext(
    private val stepExecutor: ((taskName: String, step: PipelineStep) -> Unit)? = null,
) {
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
                        val scope = PipelineScope(stepExecutor)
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
    private class PipelineScope(
        private val stepExecutor: ((taskName: String, step: PipelineStep) -> Unit)?,
    ) {
        private var name: String? = null
        private var description: String? = null
        private var agent: PipelineAgent? = null
        private var triggers: List<PipelineTrigger>? = null
        private var tasks: List<PipelineTask>? = null
        private val env = LinkedHashMap<String, String>()

        /**
         * 声明流水线名称，保存时覆盖基础配置并锁定不可修改。
         *
         * @param pipelineName 流水线名称
         */
        @Suppress("unused")
        fun name(pipelineName: String) {
            val trimmed = pipelineName.trim()
            if (trimmed.isEmpty()) {
                throw PipelineDslException(
                    message = "Pipeline name must not be blank",
                    messageTag = "pipeline.dsl.error.pipeline_name_blank",
                )
            }
            if (name != null) {
                throw PipelineDslException(
                    message = "Duplicate 'name' declaration in pipeline",
                    messageTag = "pipeline.dsl.error.pipeline_name_duplicate",
                )
            }
            name = trimmed
        }

        /**
         * 声明流水线描述，保存时覆盖基础配置并锁定不可修改。
         *
         * @param text 流水线描述
         */
        @Suppress("unused")
        fun description(text: String) {
            if (description != null) {
                throw PipelineDslException(
                    message = "Duplicate 'description' declaration in pipeline",
                    messageTag = "pipeline.dsl.error.pipeline_description_duplicate",
                )
            }
            description = text.trim()
        }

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
         * 校验并提取 `triggers { ... }` 块配置，拦截重复声明。
         *
         * @param body `triggers { ... }` 闭包
         */
        @Suppress("unused")
        fun triggers(body: Closure<*>) {
            if (triggers != null) {
                throw PipelineDslException(
                    message = "Duplicate 'triggers' block in pipeline",
                    messageTag = "pipeline.dsl.error.triggers_duplicate",
                )
            }
            triggers = TriggersDsl.check(body)
        }

        /**
         * 声明流水线级环境变量（键值对 Map 形式）。
         *
         * @param vars 环境变量键值对
         */
        @Suppress("unused")
        fun env(vars: Map<*, *>) {
            PipelineEnvHelper.putAllValidated(env, vars)
        }

        /**
         * 声明单个流水线级环境变量。
         *
         * @param key 变量名
         * @param value 变量值
         */
        @Suppress("unused")
        fun env(
            key: String,
            value: Any?,
        ) {
            PipelineEnvHelper.putValidated(env, key, value)
        }

        /**
         * 校验并提取 `tasks { ... }` 块配置，拦截重复声明。
         *
         * @param body `tasks { ... }` 闭包
         */
        @Suppress("unused")
        fun tasks(body: Closure<*>) {
            if (tasks != null) {
                throw PipelineDslException(
                    message = "Duplicate 'tasks' block in pipeline",
                    messageTag = "pipeline.dsl.error.tasks_duplicate",
                )
            }
            tasks =
                if (stepExecutor != null) {
                    TasksDsl.runtime(body, env.toMap(), stepExecutor)
                } else {
                    TasksDsl.check(body, env.toMap())
                }
        }

        /**
         * 组装当前采集到的流水线定义，要求必须声明 `name`。
         *
         * @return [PipelineDefinition]
         */
        fun toDefinition(): PipelineDefinition {
            val resolvedName =
                name ?: throw PipelineDslException(
                    message = "'pipeline' block must declare 'name'",
                    messageTag = "pipeline.dsl.error.pipeline_name_required",
                )
            return PipelineDefinition(
                name = resolvedName,
                description = description,
                agent = agent,
                triggers = triggers.orEmpty(),
                tasks = tasks.orEmpty(),
                env = env.toMap(),
            )
        }
    }
}
