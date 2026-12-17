package com.mewrix.noxfalcon.engine.pipeline

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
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
    fun `parses agent block with node name`() {
        val definition =
            pipelineDsl.parse(
                """
                pipeline {
                    agent {
                        name 'wsl'
                    }
                }
                """.trimIndent(),
            )

        assertEquals(
            PipelineDefinition(agent = PipelineAgent.Named(name = "wsl")),
            definition,
        )
    }

    @Test
    fun `rejects invalid agent and extra top-level statements`() {
        val invalidScripts =
            listOf(
                "def x = 1",
                "pipeline {}\npipeline {}",
                "while (true) {}\npipeline {}",
                "pipeline('not-a-closure')",
                "pipeline { agent('wsl') }",
                "pipeline { agent {} }",
                "pipeline { agent { name('') } }",
                "pipeline { agent { name(123) } }",
                "pipeline { agent { name 'a'; name 'b' } }",
                "pipeline { agent { label 'a' } }",
                "pipeline { agent { name 'a' }; agent { name 'b' } }",
            )

        for (script in invalidScripts) {
            assertThrows(PipelineDslException::class.java, { pipelineDsl.parse(script) }, "Should reject: $script")
        }
    }
}
