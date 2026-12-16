package com.mewrix.noxfalcon.engine.pipeline

import groovy.lang.GroovyShell
import groovy.lang.Script
import org.springframework.stereotype.Component

/**
 * Groovy 流水线脚本编译异常。
 *
 * @property message 英文异常描述
 * @property cause 原始编译异常
 */
class GroovyCompileException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Groovy 流水线脚本编译器，仅负责语法解析与字节码编译。
 */
@Component
class GroovyCompiler {
    /**
     * 编译 Groovy 脚本文本为可执行的 [Script] 实例。
     *
     * @param scriptText Groovy 脚本文本
     * @return 编译后的 [Script] 实例
     */
    fun compile(scriptText: String): Script {
        if (scriptText.isBlank()) {
            throw GroovyCompileException("Groovy script cannot be blank")
        }
        return try {
            val shell = GroovyShell(javaClass.classLoader)
            shell.parse(scriptText)
        } catch (ex: Exception) {
            throw GroovyCompileException("Failed to compile Groovy script: ${ex.message}", ex)
        }
    }
}
