package com.mewrix.noxfalcon.engine.pipeline

import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.stmt.Statement
import org.codehaus.groovy.classgen.GeneratorContext
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.control.customizers.CompilationCustomizer
import org.springframework.stereotype.Component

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
 * 流水线 DSL 关键字唯一事实来源，同时驱动 AST 解析与编辑器语法补全元信息。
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
}

/**
 * 流水线外部 DSL 解析异常。
 *
 * @property message 英文异常描述
 * @property cause 原始触发异常
 */
class PipelineDslException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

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
 * 从 Groovy `pipeline { ... }` 脚本静态提取的流水线配置定义。
 *
 * @property agent 执行节点选择器（未声明时为 `null`）
 */
data class PipelineDefinition(
    val agent: PipelineAgent? = null,
)

/**
 * 流水线外部 `pipeline { ... }` DSL 解析器，仅通过 AST 静态分析校验并提取配置，不执行任何脚本代码。
 */
@Component
class PipelineDsl(
    private val compiler: GroovyCompiler,
) {
    /**
     * 静态编译并解析脚本顶层 `pipeline { ... }` 块配置（零运行期执行）。
     *
     * @param scriptText Groovy 流水线脚本文本
     * @return 解析得到的 [PipelineDefinition]
     */
    fun parse(scriptText: String): PipelineDefinition {
        var validationError: String? = null
        var parsedDefinition = PipelineDefinition()

        val customizer =
            object : CompilationCustomizer(CompilePhase.SEMANTIC_ANALYSIS) {
                override fun call(
                    source: SourceUnit,
                    context: GeneratorContext,
                    classNode: ClassNode,
                ) {
                    if (!classNode.isScript) {
                        return
                    }
                    try {
                        val statements =
                            source.ast.statementBlock
                                ?.statements
                                .orEmpty()
                        if (statements.size != 1) {
                            throw PipelineDslException(
                                "Script must contain only a single top-level 'pipeline { ... }' block",
                            )
                        }
                        val pipelineClosure =
                            extractSingleClosureCall(statements.first(), PipelineDslSymbol.PIPELINE.keyword)
                                ?: throw PipelineDslException(
                                    "Script must contain only a single top-level 'pipeline { ... }' block",
                                )
                        parsedDefinition = parsePipelineBody(pipelineClosure)
                    } catch (ex: PipelineDslException) {
                        validationError = ex.message
                    }
                }
            }

        compiler.compile(scriptText, customizer)
        validationError?.let { throw PipelineDslException(it) }
        return parsedDefinition
    }

    /**
     * 静态校验脚本顶层是否仅包含唯一一个 `pipeline { ... }` 块（零运行期执行）。
     *
     * @param scriptText Groovy 流水线脚本文本
     */
    fun validateShell(scriptText: String) {
        parse(scriptText)
    }

    /**
     * 从 `pipeline { ... }` 闭包体 AST 中提取已支持的配置块（当前包含 `agent`）。
     *
     * @param pipelineClosure `pipeline` 块对应的闭包 AST 节点
     * @return 解析得到的 [PipelineDefinition]
     */
    private fun parsePipelineBody(pipelineClosure: ClosureExpression): PipelineDefinition {
        val bodyBlock = pipelineClosure.code as? BlockStatement ?: return PipelineDefinition()
        var agent: PipelineAgent? = null

        for (statement in bodyBlock.statements) {
            val exprStmt = statement as? ExpressionStatement ?: continue
            val call = exprStmt.expression as? MethodCallExpression ?: continue
            if (call.methodAsString != PipelineDslSymbol.AGENT.keyword) {
                continue
            }
            if (agent != null) {
                throw PipelineDslException("Duplicate 'agent' block in pipeline")
            }
            val agentClosure =
                extractSingleClosureCall(statement, PipelineDslSymbol.AGENT.keyword)
                    ?: throw PipelineDslException("'agent' must accept a single closure block")
            agent = parseAgentBody(agentClosure)
        }

        return PipelineDefinition(agent = agent)
    }

    /**
     * 解析 `agent { ... }` 闭包体内的节点选择器配置（当前支持 `name '...'`）。
     *
     * @param agentClosure `agent` 块对应的闭包 AST 节点
     * @return 解析得到的 [PipelineAgent]
     */
    private fun parseAgentBody(agentClosure: ClosureExpression): PipelineAgent {
        val block =
            agentClosure.code as? BlockStatement
                ?: throw PipelineDslException("'agent' block must declare 'name'")
        var selectedName: String? = null

        for (statement in block.statements) {
            val exprStmt =
                statement as? ExpressionStatement
                    ?: throw PipelineDslException("Only directive declarations are allowed inside 'agent'")
            val call =
                exprStmt.expression as? MethodCallExpression
                    ?: throw PipelineDslException("Only directive declarations are allowed inside 'agent'")
            if (!call.isImplicitThis) {
                throw PipelineDslException("Agent directives must not have an explicit receiver")
            }

            when (call.methodAsString) {
                PipelineDslSymbol.AGENT_NAME.keyword -> {
                    if (selectedName != null) {
                        throw PipelineDslException("Duplicate 'name' declaration in 'agent'")
                    }
                    val args = extractArgs(call)
                    if (args.size != 1) {
                        throw PipelineDslException("'name' requires a single string argument")
                    }
                    val nodeName = extractStringLiteral(args.first(), "agent name").trim()
                    if (nodeName.isEmpty()) {
                        throw PipelineDslException("Agent name must not be blank")
                    }
                    selectedName = nodeName
                }

                else -> {
                    throw PipelineDslException("Unsupported agent directive '${call.methodAsString}'")
                }
            }
        }

        val resolvedName =
            selectedName ?: throw PipelineDslException("'agent' block must declare 'name'")
        return PipelineAgent.Named(name = resolvedName)
    }

    /**
     * 若语句为无接收者且仅接收单个闭包参数的指定方法调用，则返回该闭包 AST 节点。
     *
     * @param statement AST 语句节点
     * @param expectedMethod 期望的方法名
     * @return 匹配的 [ClosureExpression]，不匹配时返回 `null`
     */
    private fun extractSingleClosureCall(
        statement: Statement,
        expectedMethod: String,
    ): ClosureExpression? {
        val exprStmt = statement as? ExpressionStatement ?: return null
        val call = exprStmt.expression as? MethodCallExpression ?: return null
        if (!call.isImplicitThis || call.methodAsString != expectedMethod) {
            return null
        }
        val args = call.arguments as? ArgumentListExpression ?: return null
        if (args.expressions.size != 1) {
            return null
        }
        return args.expressions.first() as? ClosureExpression
    }

    /**
     * 提取方法调用的位置参数列表。
     *
     * @param call 方法调用 AST 节点
     * @return 参数表达式列表
     */
    private fun extractArgs(call: MethodCallExpression): List<Expression> {
        val args =
            call.arguments as? ArgumentListExpression
                ?: throw PipelineDslException("Directive '${call.methodAsString}' must use positional arguments")
        return args.expressions
    }

    /**
     * 从参数表达式提取静态字符串字面量，禁止运行期动态求值。
     *
     * @param expr 参数表达式节点
     * @param fieldName 字段名称（用于错误提示）
     * @return 字符串字面量内容
     */
    private fun extractStringLiteral(
        expr: Expression,
        fieldName: String,
    ): String {
        val constant = expr as? ConstantExpression
        val value = constant?.value
        if (value !is String) {
            throw PipelineDslException("Expected string literal for $fieldName")
        }
        return value
    }
}
