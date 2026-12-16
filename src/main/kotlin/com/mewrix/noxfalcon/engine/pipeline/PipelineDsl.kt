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
 * 流水线外部 `pipeline { ... }` 框架空壳校验器，仅通过 AST 静态分析校验顶层声明，不执行任何脚本代码。
 */
@Component
class PipelineDsl(
    private val compiler: GroovyCompiler,
) {
    /**
     * 静态编译并校验脚本顶层是否仅包含唯一一个 `pipeline { ... }` 块（零运行期执行）。
     *
     * @param scriptText Groovy 流水线脚本文本
     */
    fun validateShell(scriptText: String) {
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
                    val statements =
                        source.ast.statementBlock
                            ?.statements
                            .orEmpty()
                    if (statements.size != 1 || !isPipelineCallStatement(statements.first())) {
                        validationError =
                            "Script must contain only a single top-level 'pipeline { ... }' block"
                    }
                }
            }

        compiler.compile(scriptText, customizer)
        validationError?.let { throw PipelineDslException(it) }
    }

    /**
     * 判断给定 AST 语句是否为无接收者、单闭包参数的 `pipeline { ... }` 调用。
     *
     * @param statement AST 顶层语句节点
     * @return 符合 `pipeline { ... }` 形式返回 `true`
     */
    private fun isPipelineCallStatement(statement: Statement): Boolean {
        val exprStmt = statement as? ExpressionStatement ?: return false
        val call = exprStmt.expression as? MethodCallExpression ?: return false
        if (!call.isImplicitThis || call.methodAsString != PIPELINE_BLOCK_NAME) {
            return false
        }
        val args = call.arguments as? ArgumentListExpression ?: return false
        return args.expressions.size == 1 && args.expressions.first() is ClosureExpression
    }

    companion object {
        private const val PIPELINE_BLOCK_NAME = "pipeline"
    }
}
