package com.mewrix.noxfalcon.engine.pipeline

import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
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
 * 从 Groovy `pipeline { ... }` 脚本静态提取的流水线定义占位对象。
 */
class PipelineDefinition {
    override fun equals(other: Any?): Boolean = other is PipelineDefinition

    override fun hashCode(): Int = javaClass.hashCode()
}

/**
 * 流水线外部 `pipeline { ... }` DSL 解析器，仅通过 AST 静态分析校验顶层外壳，不执行任何脚本代码。
 */
@Component
class PipelineDsl(
    private val compiler: GroovyCompiler,
) {
    /**
     * 静态编译并校验脚本顶层 `pipeline { ... }` 块结构（零运行期执行）。
     *
     * @param scriptText Groovy 流水线脚本文本
     * @return 解析得到的 [PipelineDefinition]
     */
    fun parse(scriptText: String): PipelineDefinition {
        var validationError: String? = null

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
                        if (statements.size != 1 ||
                            extractSingleClosureCall(statements.first(), PipelineDslSymbol.PIPELINE.keyword) == null
                        ) {
                            throw PipelineDslException(
                                "Script must contain only a single top-level 'pipeline { ... }' block",
                            )
                        }
                    } catch (ex: PipelineDslException) {
                        validationError = ex.message
                    }
                }
            }

        compiler.compile(scriptText, customizer)
        validationError?.let { throw PipelineDslException(it) }
        return PipelineDefinition()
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
}
