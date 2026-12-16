package com.mewrix.noxfalcon.engine.pipeline

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PipelineDslTest {
    private val pipelineDsl = PipelineDsl(GroovyCompiler())

    @Test
    fun `accepts single pipeline shell block without executing it`() {
        assertDoesNotThrow {
            pipelineDsl.validateShell(
                """
                pipeline {
                    while (true) {
                        // 验证阶段仅做 AST 静态校验，不会执行该死循环
                    }
                }
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `rejects missing duplicate or extra top-level statements`() {
        val invalidScripts =
            listOf(
                "def x = 1",
                "pipeline {}\npipeline {}",
                "while (true) {}\npipeline {}",
                "pipeline('not-a-closure')",
            )

        for (script in invalidScripts) {
            assertThrows(
                PipelineDslException::class.java,
                { pipelineDsl.validateShell(script) },
                "Should reject: $script",
            )
        }
    }
}
