package com.mewrix.noxfalcon.engine.workflow

import groovy.lang.Binding
import groovy.lang.GroovyShell
import groovy.lang.Script
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.expr.ClassExpression
import org.codehaus.groovy.ast.expr.ConstructorCallExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.PropertyExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.classgen.GeneratorContext
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.control.customizers.CompilationCustomizer
import org.codehaus.groovy.control.customizers.SecureASTCustomizer
import org.springframework.stereotype.Component

/**
 * Groovy 流水线脚本沙箱校验异常。
 *
 * @property message 英文异常描述
 */
class GroovySandboxException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Groovy 运行时沙箱编译器与求值器，在编译期拦截危险类、包导入与本地命令执行调用。
 */
@Component
class GroovyPipelineSandbox {
    private val compilerConfig: CompilerConfiguration = createCompilerConfiguration()

    /**
     * 编译并校验 Groovy 脚本语法与沙箱安全规则。
     *
     * @param scriptText Groovy DSL 脚本文本
     * @return 已通过校验的可执行 Groovy [Script] 实例
     */
    fun compile(scriptText: String): Script {
        if (scriptText.isBlank()) {
            throw GroovySandboxException("Pipeline script cannot be blank")
        }
        return try {
            val shell = GroovyShell(javaClass.classLoader, Binding(), compilerConfig)
            shell.parse(scriptText)
        } catch (ex: GroovySandboxException) {
            throw ex
        } catch (ex: Exception) {
            throw GroovySandboxException("Failed to compile Groovy script: ${ex.message}", ex)
        }
    }

    /**
     * 在指定变量绑定上下文中编译并执行 Groovy 脚本。
     *
     * @param scriptText Groovy DSL 脚本文本
     * @param binding 注入脚本上下文的变量与闭包绑定
     * @return 脚本返回值
     */
    fun evaluate(
        scriptText: String,
        binding: Binding = Binding(),
    ): Any? {
        val script = compile(scriptText)
        script.binding = binding
        return script.run()
    }

    /**
     * 构建启用 AST 白/黑名单限制的 Groovy 编译配置。
     *
     * @return 受限的 [CompilerConfiguration]
     */
    private fun createCompilerConfiguration(): CompilerConfiguration {
        val secureCustomizer =
            SecureASTCustomizer().apply {
                isClosuresAllowed = true
                isMethodDefinitionAllowed = true
                isPackageAllowed = false
                setAllowedImports(emptyList())
                setAllowedStarImports(emptyList())
                setAllowedStaticImports(emptyList())
                setAllowedStaticStarImports(emptyList())
                setDisallowedReceiversClasses(BLOCKED_RECEIVER_CLASSES)
            }
        val astGuard = SandboxAstGuardCustomizer()
        return CompilerConfiguration().apply {
            addCompilationCustomizers(secureCustomizer, astGuard)
        }
    }

    /**
     * 补充检查 AST 中的危险构造器、静态属性访问及 Groovy GDK `execute` 进程调用。
     */
    private class SandboxAstGuardCustomizer : CompilationCustomizer(CompilePhase.CONVERSION) {
        override fun call(
            source: SourceUnit,
            context: GeneratorContext,
            classNode: ClassNode,
        ) {
            val visitor =
                object : CodeVisitorSupport() {
                    override fun visitClassExpression(expression: ClassExpression) {
                        checkTypeName(expression.type.name)
                        super.visitClassExpression(expression)
                    }

                    override fun visitConstructorCallExpression(call: ConstructorCallExpression) {
                        checkTypeName(call.type.name)
                        super.visitConstructorCallExpression(call)
                    }

                    override fun visitVariableExpression(expression: VariableExpression) {
                        if (BLOCKED_SIMPLE_NAMES.contains(expression.name)) {
                            throw GroovySandboxException(
                                "Access to restricted symbol '${expression.name}' is not allowed",
                            )
                        }
                        super.visitVariableExpression(expression)
                    }

                    override fun visitPropertyExpression(expression: PropertyExpression) {
                        val propName = expression.propertyAsString
                        if (propName != null && BLOCKED_PROPERTIES.contains(propName)) {
                            throw GroovySandboxException("Access to restricted property '$propName' is not allowed")
                        }
                        super.visitPropertyExpression(expression)
                    }

                    override fun visitMethodCallExpression(call: MethodCallExpression) {
                        val methodName = call.methodAsString
                        if (methodName != null && BLOCKED_METHODS.contains(methodName)) {
                            throw GroovySandboxException("Invocation of restricted method '$methodName' is not allowed")
                        }
                        super.visitMethodCallExpression(call)
                    }
                }
            for (method in classNode.methods) {
                method.code?.visit(visitor)
            }
            for (statement in classNode.objectInitializerStatements) {
                statement.visit(visitor)
            }
        }

        private fun checkTypeName(rawName: String) {
            val normalized = rawName.trim()
            val simpleName = normalized.substringAfterLast('.')
            if (BLOCKED_TYPE_PREFIXES.any { normalized.startsWith(it) } ||
                BLOCKED_SIMPLE_NAMES.contains(simpleName)
            ) {
                throw GroovySandboxException("Access to restricted type '$normalized' is not allowed")
            }
        }
    }

    companion object {
        private val BLOCKED_RECEIVER_CLASSES =
            listOf(
                System::class.java,
                Runtime::class.java,
                ProcessBuilder::class.java,
                Class::class.java,
                ClassLoader::class.java,
                Thread::class.java,
                java.io.File::class.java,
            )

        private val BLOCKED_SIMPLE_NAMES =
            setOf(
                "System",
                "Runtime",
                "ProcessBuilder",
                "File",
                "Files",
                "Paths",
                "Path",
                "Class",
                "ClassLoader",
                "Thread",
                "GroovyShell",
                "Eval",
                "ScriptEngineManager",
                "Socket",
                "ServerSocket",
            )

        private val BLOCKED_TYPE_PREFIXES =
            listOf(
                "java.lang.Runtime",
                "java.lang.System",
                "java.lang.ProcessBuilder",
                "java.lang.Class",
                "java.lang.Thread",
                "java.lang.reflect.",
                "java.io.",
                "java.nio.file.",
                "java.net.",
                "groovy.lang.GroovyShell",
                "groovy.util.Eval",
                "javax.script.",
            )

        private val BLOCKED_METHODS = setOf("execute", "forName", "getRuntime", "exit", "halt", "load", "loadLibrary")

        private val BLOCKED_PROPERTIES = setOf("classLoader", "metaClass")
    }
}
