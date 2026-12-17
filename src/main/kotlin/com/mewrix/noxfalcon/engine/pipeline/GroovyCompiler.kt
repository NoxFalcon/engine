package com.mewrix.noxfalcon.engine.pipeline

import groovy.lang.Binding
import groovy.lang.Closure
import groovy.lang.GString
import groovy.lang.GroovyShell
import groovy.lang.Range
import groovy.lang.Script
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.BinaryExpression
import org.codehaus.groovy.ast.expr.BooleanExpression
import org.codehaus.groovy.ast.expr.CastExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.DeclarationExpression
import org.codehaus.groovy.ast.expr.ElvisOperatorExpression
import org.codehaus.groovy.ast.expr.GStringExpression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MapEntryExpression
import org.codehaus.groovy.ast.expr.MapExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.NamedArgumentListExpression
import org.codehaus.groovy.ast.expr.NotExpression
import org.codehaus.groovy.ast.expr.PostfixExpression
import org.codehaus.groovy.ast.expr.PrefixExpression
import org.codehaus.groovy.ast.expr.PropertyExpression
import org.codehaus.groovy.ast.expr.RangeExpression
import org.codehaus.groovy.ast.expr.TernaryExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.ast.expr.UnaryMinusExpression
import org.codehaus.groovy.ast.expr.UnaryPlusExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.BreakStatement
import org.codehaus.groovy.ast.stmt.CaseStatement
import org.codehaus.groovy.ast.stmt.CatchStatement
import org.codehaus.groovy.ast.stmt.ContinueStatement
import org.codehaus.groovy.ast.stmt.EmptyStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.stmt.ForStatement
import org.codehaus.groovy.ast.stmt.IfStatement
import org.codehaus.groovy.ast.stmt.ReturnStatement
import org.codehaus.groovy.ast.stmt.SwitchStatement
import org.codehaus.groovy.ast.stmt.ThrowStatement
import org.codehaus.groovy.ast.stmt.TryCatchStatement
import org.codehaus.groovy.ast.stmt.WhileStatement
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.customizers.CompilationCustomizer
import org.codehaus.groovy.control.customizers.SecureASTCustomizer
import org.springframework.stereotype.Component

/**
 * Groovy 流水线脚本编译异常（含语法错误与白名单沙箱拦截）。
 *
 * @property message 英文异常描述
 * @property cause 原始编译异常
 */
class GroovyCompileException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Groovy 流水线脚本编译器，启用严格白名单 AST 沙箱，仅允许基础语法与安全值类型。
 */
@Component
class GroovyCompiler {
    private val compilerConfig: CompilerConfiguration = createCompilerConfiguration()

    /**
     * 编译 Groovy 脚本文本为可执行的 [Script] 实例，并应用白名单沙箱与可选附加编译器定制器。
     *
     * @param scriptText Groovy 脚本文本
     * @param extraCustomizer 可选附加 AST 校验定制器
     * @return 通过白名单校验并编译后的 [Script] 实例
     */
    fun compile(
        scriptText: String,
        extraCustomizer: CompilationCustomizer? = null,
    ): Script {
        if (scriptText.isBlank()) {
            throw GroovyCompileException("Groovy script cannot be blank")
        }
        val effectiveConfig =
            if (extraCustomizer == null) {
                compilerConfig
            } else {
                createCompilerConfiguration(extraCustomizer)
            }
        return try {
            val shell = GroovyShell(javaClass.classLoader, Binding(), effectiveConfig)
            shell.parse(scriptText)
        } catch (ex: GroovyCompileException) {
            throw ex
        } catch (ex: Exception) {
            throw GroovyCompileException("Failed to compile Groovy script: ${ex.message}", ex)
        }
    }

    /**
     * 构建仅放行基础语法、禁止包导入与构造器/类静态调用的白名单编译配置。
     *
     * @param extraCustomizer 可选附加编译期定制器
     * @return 受限的 [CompilerConfiguration]
     */
    private fun createCompilerConfiguration(extraCustomizer: CompilationCustomizer? = null): CompilerConfiguration {
        val secureCustomizer =
            SecureASTCustomizer().apply {
                isClosuresAllowed = true
                isMethodDefinitionAllowed = true
                isPackageAllowed = false
                isIndirectImportCheckEnabled = false

                allowedImports = emptyList()
                allowedStarImports = emptyList()
                allowedStaticImports = emptyList()
                allowedStaticStarImports = emptyList()

                allowedStatements = ALLOWED_STATEMENTS
                allowedExpressions = ALLOWED_EXPRESSIONS
                setAllowedReceiversClasses(ALLOWED_RECEIVERS)

                addExpressionCheckers(
                    { expr ->
                        when (expr) {
                            is MethodCallExpression -> {
                                val method = expr.methodAsString
                                method != null && !BLOCKED_METHODS.contains(method)
                            }

                            is PropertyExpression -> {
                                val prop = expr.propertyAsString
                                prop != null && !BLOCKED_PROPERTIES.contains(prop)
                            }

                            else -> {
                                true
                            }
                        }
                    },
                )
            }

        return CompilerConfiguration().apply {
            addCompilationCustomizers(secureCustomizer)
            if (extraCustomizer != null) {
                addCompilationCustomizers(extraCustomizer)
            }
        }
    }

    companion object {
        private val ALLOWED_STATEMENTS =
            listOf(
                BlockStatement::class.java,
                ExpressionStatement::class.java,
                ReturnStatement::class.java,
                IfStatement::class.java,
                ForStatement::class.java,
                WhileStatement::class.java,
                BreakStatement::class.java,
                ContinueStatement::class.java,
                SwitchStatement::class.java,
                CaseStatement::class.java,
                TryCatchStatement::class.java,
                CatchStatement::class.java,
                ThrowStatement::class.java,
                EmptyStatement::class.java,
            )

        private val ALLOWED_EXPRESSIONS =
            listOf(
                ArgumentListExpression::class.java,
                BinaryExpression::class.java,
                BooleanExpression::class.java,
                CastExpression::class.java,
                ClosureExpression::class.java,
                ConstantExpression::class.java,
                DeclarationExpression::class.java,
                ElvisOperatorExpression::class.java,
                GStringExpression::class.java,
                ListExpression::class.java,
                MapEntryExpression::class.java,
                MapExpression::class.java,
                MethodCallExpression::class.java,
                NamedArgumentListExpression::class.java,
                NotExpression::class.java,
                PostfixExpression::class.java,
                PrefixExpression::class.java,
                PropertyExpression::class.java,
                RangeExpression::class.java,
                TernaryExpression::class.java,
                TupleExpression::class.java,
                UnaryMinusExpression::class.java,
                UnaryPlusExpression::class.java,
                VariableExpression::class.java,
            )

        private val ALLOWED_RECEIVERS =
            listOf(
                Any::class.java,
                String::class.java,
                GString::class.java,
                Boolean::class.java,
                Number::class.java,
                Collection::class.java,
                Map::class.java,
                Closure::class.java,
                Range::class.java,
            )

        // 禁止在字符串/对象等白名单接收者上调用 GDK 进程执行或元编程反射方法
        private val BLOCKED_METHODS =
            setOf(
                "execute",
                "invokeMethod",
                "getMetaClass",
                "setMetaClass",
                "getProperty",
                "setProperty",
                "evaluate",
            )

        private val BLOCKED_PROPERTIES =
            setOf(
                "class",
                "metaClass",
            )
    }
}
