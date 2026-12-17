package com.mewrix.noxfalcon.engine.pipeline.dsl

/**
 * 流水线 DSL 作用域分类。
 *
 * @property id 作用域标识
 */
enum class PipelineDslScope(
    val id: String,
) {
    TOP_LEVEL("top_level"),
    PIPELINE("pipeline"),
    AGENT("agent"),
    TRIGGERS("triggers"),
    TASKS("tasks"),
    TASK("task"),
}

/**
 * 流水线 DSL 语法元素类别。
 *
 * @property id 类别标识
 */
enum class PipelineDslKind(
    val id: String,
) {
    BLOCK("block"),
    DIRECTIVE("directive"),
}

/**
 * 流水线 DSL 关键字唯一事实来源，同时驱动 DSL 委派与编辑器语法补全元信息。
 *
 * @property keyword DSL 关键字名称
 * @property kind 语法类别
 * @property scope 适用作用域
 * @property detail 简明签名提示
 * @property docTag 国际化说明键
 * @property insertText CodeMirror 片段插入模板
 */
enum class PipelineDslSymbol(
    val keyword: String,
    val kind: PipelineDslKind,
    val scope: PipelineDslScope,
    val detail: String,
    val docTag: String,
    val insertText: String,
) {
    PIPELINE(
        keyword = "pipeline",
        kind = PipelineDslKind.BLOCK,
        scope = PipelineDslScope.TOP_LEVEL,
        detail = "pipeline { ... }",
        docTag = "pipeline.dsl.pipeline.doc",
        insertText = $$"pipeline {\n  ${1}\n}",
    ),
    PIPELINE_NAME(
        keyword = "name",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.PIPELINE,
        detail = "name(pipelineName)",
        docTag = "pipeline.dsl.name.doc",
        insertText = $$"name '${1:pipeline-name}'",
    ),
    PIPELINE_DESCRIPTION(
        keyword = "description",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.PIPELINE,
        detail = "description(text)",
        docTag = "pipeline.dsl.description.doc",
        insertText = $$"description '${1:description}'",
    ),
    PIPELINE_ENV(
        keyword = "env",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.PIPELINE,
        detail = "env(key: value)",
        docTag = "pipeline.dsl.env.doc",
        insertText = $$"env ${1:KEY}: '${2:value}'",
    ),
    AGENT(
        keyword = "agent",
        kind = PipelineDslKind.BLOCK,
        scope = PipelineDslScope.PIPELINE,
        detail = "agent { ... }",
        docTag = "pipeline.dsl.agent.doc",
        insertText = $$"agent {\n  name '${1:node-name}'\n}",
    ),
    AGENT_NAME(
        keyword = "name",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.AGENT,
        detail = "name(nodeName)",
        docTag = "pipeline.dsl.agent.name.doc",
        insertText = $$"name '${1:node-name}'",
    ),
    TRIGGERS(
        keyword = "triggers",
        kind = PipelineDslKind.BLOCK,
        scope = PipelineDslScope.PIPELINE,
        detail = "triggers { ... }",
        docTag = "pipeline.dsl.triggers.doc",
        insertText = $$"triggers {\n  manual()\n}",
    ),
    TRIGGER_MANUAL(
        keyword = "manual",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.TRIGGERS,
        detail = "manual()",
        docTag = "pipeline.dsl.triggers.manual.doc",
        insertText = "manual()",
    ),
    TRIGGER_CRON(
        keyword = "cron",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.TRIGGERS,
        detail = "cron(expression)",
        docTag = "pipeline.dsl.triggers.cron.doc",
        insertText = $$"cron('${1:0 * * * *}')",
    ),
    TASKS(
        keyword = "tasks",
        kind = PipelineDslKind.BLOCK,
        scope = PipelineDslScope.PIPELINE,
        detail = "tasks { ... }",
        docTag = "pipeline.dsl.tasks.doc",
        insertText = $$"tasks {\n  task('${1:build}') {\n    \n  }\n}",
    ),
    TASK(
        keyword = "task",
        kind = PipelineDslKind.BLOCK,
        scope = PipelineDslScope.TASKS,
        detail = "task(name) { ... }",
        docTag = "pipeline.dsl.task.doc",
        insertText = $$"task('${1:build}') {\n  \n}",
    ),
    TASK_SH(
        keyword = "sh",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.TASK,
        detail = "sh(script)",
        docTag = "pipeline.dsl.task.sh.doc",
        insertText = $$"sh '${1:echo hello}'",
    ),
    TASK_ENV(
        keyword = "env",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.TASK,
        detail = "env(key: value)",
        docTag = "pipeline.dsl.task.env.doc",
        insertText = $$"env ${1:KEY}: '${2:value}'",
    ),
    TASK_TIMEOUT(
        keyword = "timeout",
        kind = PipelineDslKind.DIRECTIVE,
        scope = PipelineDslScope.TASK,
        detail = "timeout(seconds)",
        docTag = "pipeline.dsl.task.timeout.doc",
        insertText = $$"timeout ${1:60}",
    ),
}

/**
 * 流水线外部 DSL 解析或校验异常。
 *
 * @property message 英文异常描述
 * @property cause 原始触发异常
 * @property messageTag 可选国际化消息键
 * @property messageArgs 国际化消息格式化参数
 */
class PipelineDslException(
    message: String,
    cause: Throwable? = null,
    val messageTag: String? = null,
    val messageArgs: List<Any> = emptyList(),
) : RuntimeException(message, cause)

/**
 * 从 Groovy `pipeline { ... }` 脚本解析得到的流水线配置定义。
 *
 * @property name 脚本中声明的流水线名称
 * @property description 脚本中声明的流水线描述（未声明时为 `null`）
 * @property agent 执行节点选择器（未声明时为 `null`）
 * @property triggers 已声明的触发器列表
 * @property tasks 已声明的任务列表
 * @property env 流水线级环境变量映射
 */
data class PipelineDefinition(
    val name: String = "",
    val description: String? = null,
    val agent: PipelineAgent? = null,
    val triggers: List<PipelineTrigger> = emptyList(),
    val tasks: List<PipelineTask> = emptyList(),
    val env: Map<String, String> = emptyMap(),
)

/**
 * 环境变量 DSL 共享校验与合并工具。
 */
internal object PipelineEnvHelper {
    private val ENV_KEY_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /**
     * 校验环境变量名并将键值对写入目标映射。
     *
     * @param target 目标环境变量映射
     * @param key 变量名
     * @param value 变量值
     */
    fun putValidated(
        target: MutableMap<String, String>,
        key: String,
        value: Any?,
    ) {
        val trimmed = key.trim()
        if (!ENV_KEY_PATTERN.matches(trimmed)) {
            throw PipelineDslException(
                message = "Invalid environment variable name '$key'",
                messageTag = "pipeline.dsl.error.env_name_invalid",
                messageArgs = listOf(key),
            )
        }
        target[trimmed] = value?.toString() ?: ""
    }

    /**
     * 批量校验并写入环境变量映射。
     *
     * @param target 目标环境变量映射
     * @param vars 原始键值对
     */
    fun putAllValidated(
        target: MutableMap<String, String>,
        vars: Map<*, *>,
    ) {
        for ((rawKey, rawValue) in vars) {
            val key = rawKey?.toString() ?: ""
            putValidated(target, key, rawValue)
        }
    }
}
