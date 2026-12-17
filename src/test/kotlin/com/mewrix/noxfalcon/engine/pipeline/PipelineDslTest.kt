package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineAgent
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDefinition
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDslException
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineTrigger
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PipelineDslTest {
    private val runtime = GroovyRuntime(GroovyCompiler())
    private val pipelineDsl = PipelineDsl(runtime)

    @AfterEach
    fun tearDown() {
        runtime.destroy()
    }

    @Test
    fun `validateForSave extracts pipeline name, description, and agent node name`() {
        val definition =
            pipelineDsl.validateForSave(
                """
                pipeline {
                    name 'dsl-pipeline'
                    description 'Declared in DSL'
                    agent {
                        name 'wsl'
                    }
                    triggers {
                        manual()
                    }
                }
                """.trimIndent(),
            )

        assertEquals(
            PipelineDefinition(
                name = "dsl-pipeline",
                description = "Declared in DSL",
                agent = PipelineAgent.Named(name = "wsl"),
                triggers = listOf(PipelineTrigger.Manual),
            ),
            definition,
        )
    }

    @Test
    fun `validateForSave rejects invalid agent, missing pipeline, and infinite loops`() {
        val invalidScripts =
            listOf(
                "def x = 1",
                "pipeline {}\npipeline {}",
                "pipeline('not-a-closure')",
                "pipeline { name '' }",
                "pipeline { name 'a'; name 'b' }",
                "pipeline { description 'a'; description 'b' }",
                "pipeline { agent('wsl') }",
                "pipeline { agent {} }",
                "pipeline { agent { name('') } }",
                "pipeline { agent { name(123) } }",
                "pipeline { agent { name 'a'; name 'b' } }",
                "pipeline { agent { label 'a' } }",
                "pipeline { agent { name 'a' }; agent { name 'b' } }",
                "pipeline { triggers {} }",
                "pipeline { triggers { manual(); manual() } }",
                "pipeline { triggers { manual() }; triggers { manual() } }",
                "pipeline { while (true) {} }",
            )

        for (script in invalidScripts) {
            assertThrows(
                PipelineDslException::class.java,
                { pipelineDsl.validateForSave(script) },
                "Should reject: $script",
            )
        }
    }
}
