package com.mewrix.noxfalcon.engine.pipeline

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

class PipelineSchedulerTest {
    private val runtime = GroovyRuntime(GroovyCompiler())
    private val pipelineDsl = PipelineDsl(runtime)
    private val sandboxRuntime = PipelineSandboxRuntime(runtime)
    private val scheduler = PipelineScheduler(pipelineDsl, sandboxRuntime, maxConcurrentRuns = 1)

    @BeforeEach
    fun setUp() {
        scheduler.start()
    }

    @AfterEach
    fun tearDown() {
        scheduler.stop()
        runtime.destroy()
    }

    @Test
    fun `queues and executes valid pipeline scripts sequentially`() {
        val script =
            """
            pipeline {
                name 'scheduled-pipe'
                triggers {
                    manual()
                }
                tasks {
                    task('build') {}
                }
            }
            """.trimIndent()

        val first = scheduler.enqueue("pipe-1", script)
        val second = scheduler.enqueue("pipe-2", script)

        val firstResult = first.completion.get(5, TimeUnit.SECONDS)
        val secondResult = second.completion.get(5, TimeUnit.SECONDS)

        assertEquals(PipelineRunStatus.SUCCEEDED, firstResult.status)
        assertEquals(PipelineRunStatus.SUCCEEDED, secondResult.status)
        assertNotNull(firstResult.durationMs)
        assertEquals(PipelineRunStatus.SUCCEEDED, scheduler.getRun(first.runId)?.status)
    }
}
