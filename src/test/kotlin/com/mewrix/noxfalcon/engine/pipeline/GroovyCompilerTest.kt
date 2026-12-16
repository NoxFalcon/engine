package com.mewrix.noxfalcon.engine.pipeline

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GroovyCompilerTest {
    private val compiler = GroovyCompiler()

    @Test
    fun `compiles valid groovy script`() {
        val script =
            compiler.compile(
                """
                def x = 1 + 2
                return x
                """.trimIndent(),
            )
        assertNotNull(script)
    }

    @Test
    fun `rejects blank and invalid groovy scripts`() {
        assertThrows(GroovyCompileException::class.java) {
            compiler.compile("   ")
        }
        assertThrows(GroovyCompileException::class.java) {
            compiler.compile("def x = [1, 2")
        }
    }
}
