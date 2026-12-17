package com.mewrix.noxfalcon.engine.pipeline

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.TimeUnit

class PipelineSchedulerTest {
    private val runtime = GroovyRuntime(GroovyCompiler())
    private val sandboxRuntime = PipelineSandboxRuntime(runtime)
    private val scheduler = PipelineScheduler(sandboxRuntime, maxConcurrentRuns = 1)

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

    @Test
    fun `marks failed and timed out runs and releases concurrency slots`() {
        val failed = scheduler.enqueue("pipe-fail", "pipeline { unknown() }")
        val failedResult = failed.completion.get(5, TimeUnit.SECONDS)
        assertEquals(PipelineRunStatus.FAILED, failedResult.status)
        assertTrue(!failedResult.errorMessage.isNullOrBlank())

        val timedOut =
            scheduler.enqueue(
                pipelineId = "pipe-timeout",
                script = "pipeline { while (true) {} }",
                timeout = Duration.ofMillis(150),
            )
        val timedOutResult = timedOut.completion.get(5, TimeUnit.SECONDS)
        assertEquals(PipelineRunStatus.TIMED_OUT, timedOutResult.status)

        // 确认失败与超时均正确释放了唯一并发槽位，后续任务仍可正常调度完成
        val recovery = scheduler.enqueue("pipe-ok", "pipeline { name 'recovered' }")
        val recoveryResult = recovery.completion.get(5, TimeUnit.SECONDS)
        assertEquals(PipelineRunStatus.SUCCEEDED, recoveryResult.status)
    }
}
