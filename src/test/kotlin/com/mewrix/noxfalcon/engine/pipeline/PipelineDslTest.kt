package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineAgent
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDefinition
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDslException
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineStep
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineTask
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
                    tasks {
                        task('build') {
                            sh 'echo building'
                        }
                        task('deploy') {}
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
                tasks =
                    listOf(
                        PipelineTask(name = "build", steps = listOf(PipelineStep.Shell("echo building"))),
                        PipelineTask(name = "deploy"),
                    ),
            ),
            definition,
        )
    }

    @Test
    fun `validateForSave rejects invalid agent, missing pipeline, and infinite loops`() {
        val invalidScripts =
            listOf(
                "def x = 1",
                "pipeline {}",
                "pipeline { agent { name 'wsl' } }",
                "pipeline { name 'a' }\npipeline { name 'b' }",
                "pipeline('not-a-closure')",
                "pipeline { name '' }",
                "pipeline { name 'a'; name 'b' }",
                "pipeline { name 'a'; description 'a'; description 'b' }",
                "pipeline { name 'a'; agent('wsl') }",
                "pipeline { name 'a'; agent {} }",
                "pipeline { name 'a'; agent { name('') } }",
                "pipeline { name 'a'; agent { name(123) } }",
                "pipeline { name 'a'; agent { name 'a'; name 'b' } }",
                "pipeline { name 'a'; agent { label 'a' } }",
                "pipeline { name 'a'; agent { name 'a' }; agent { name 'b' } }",
                "pipeline { name 'a'; triggers {} }",
                "pipeline { name 'a'; triggers { manual(); manual() } }",
                "pipeline { name 'a'; triggers { cron('') } }",
                "pipeline { name 'a'; triggers { cron('not-a-cron') } }",
                "pipeline { name 'a'; triggers { cron('0 * * * *'); cron('0 * * * *') } }",
                "pipeline { name 'a'; triggers { manual() }; triggers { manual() } }",
                "pipeline { name 'a'; tasks {} }",
                "pipeline { name 'a'; tasks { task('') {} } }",
                "pipeline { name 'a'; tasks { task('build') {}; task('build') {} } }",
                "pipeline { name 'a'; tasks { task('build') { unknown() } } }",
                "pipeline { name 'a'; env 'BAD-KEY': '1' }",
                "pipeline { name 'a'; tasks { task('build') { timeout(0) } } }",
                "pipeline { name 'a'; tasks { task('build') { timeout(10); timeout(20) } } }",
                "pipeline { name 'a'; tasks { task('build') { sh '  ' } } }",
                "pipeline { name 'a'; tasks { task('a') {} }; tasks { task('b') {} } }",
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

    @Test
    fun `validateForSave extracts 5-field and 6-field cron triggers`() {
        val fiveField =
            pipelineDsl.validateForSave(
                """
                pipeline {
                    name 'cron-5'
                    triggers {
                        manual()
                        cron('*/5 * * * *')
                    }
                }
                """.trimIndent(),
            )
        assertEquals(
            listOf(PipelineTrigger.Manual, PipelineTrigger.Cron("*/5 * * * *")),
            fiveField.triggers,
        )

        val sixField =
            pipelineDsl.validateForSave(
                """
                pipeline {
                    name 'cron-6'
                    triggers {
                        cron('0 */2 * * * *')
                    }
                }
                """.trimIndent(),
            )
        assertEquals(listOf(PipelineTrigger.Cron("0 */2 * * * *")), sixField.triggers)
    }

    @Test
    fun `validateForSave extracts pipeline and task env with task timeout`() {
        val def =
            pipelineDsl.validateForSave(
                """
                pipeline {
                    name 'env-timeout'
                    env APP_ENV: 'prod', SHARED: 'base'
                    tasks {
                        task('build') {
                            env SHARED: 'override', STEP_VAR: '1'
                            timeout(120)
                            sh 'echo hi'
                        }
                    }
                }
                """.trimIndent(),
            )
        assertEquals(mapOf("APP_ENV" to "prod", "SHARED" to "base"), def.env)
        val step =
            def.tasks
                .single()
                .steps
                .single() as PipelineStep.Shell
        assertEquals(120, step.timeoutSeconds)
        assertEquals(mapOf("APP_ENV" to "prod", "SHARED" to "override", "STEP_VAR" to "1"), step.env)
    }
}
