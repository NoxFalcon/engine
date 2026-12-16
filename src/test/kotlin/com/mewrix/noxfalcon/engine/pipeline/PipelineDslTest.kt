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
    fun `parses triggers block with manual and cron expressions`() {
        val definition =
            pipelineDsl.parse(
                """
                pipeline {
                    triggers {
                        manual()
                        cron('0 */5 * * * *')
                        cron('0 0 9 * * MON-FRI', 'Asia/Shanghai')
                    }
                }
                """.trimIndent(),
            )

        assertEquals(
            PipelineDefinition(
                triggers =
                    listOf(
                        PipelineTrigger.Manual,
                        PipelineTrigger.Cron(expression = "0 */5 * * * *", timezone = null),
                        PipelineTrigger.Cron(expression = "0 0 9 * * MON-FRI", timezone = "Asia/Shanghai"),
                    ),
            ),
            definition,
        )
    }

    @Test
    fun `rejects invalid triggers and extra top-level statements`() {
        val invalidScripts =
            listOf(
                "def x = 1",
                "pipeline {}\npipeline {}",
                "while (true) {}\npipeline {}",
                "pipeline('not-a-closure')",
                "pipeline { triggers { cron('invalid-cron') } }",
                "pipeline { triggers { cron('0 * * * * *', 'Invalid/Zone') } }",
                "pipeline { triggers { manual('extra') } }",
                "pipeline { triggers { webhook() } }",
                "pipeline { triggers {} triggers {} }",
            )

        for (script in invalidScripts) {
            assertThrows(PipelineDslException::class.java, { pipelineDsl.parse(script) }, "Should reject: $script")
        }
    }
}
