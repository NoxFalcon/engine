package com.mewrix.noxfalcon.engine.pipeline

import groovy.lang.Binding
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

class PipelineSandboxRuntimeTest {
    private val runtime = GroovyRuntime(GroovyCompiler())
    private val sandboxRuntime = PipelineSandboxRuntime(runtime)

    @AfterEach
    fun tearDown() {
        runtime.destroy()
    }

    @Test
    fun `executes safe groovy script in virtual thread sandbox and returns value`() {
        val binding = Binding(mapOf("base" to 10))
        val result = sandboxRuntime.execute("base + 32", binding)

        assertEquals(SandboxExecutionStatus.SUCCEEDED, result.status)
        assertEquals(42, result.value)
        assertEquals(null, result.errorMessage)
    }

    @Test
    fun `blocks sandbox violations and returns FAILED status`() {
        val result = sandboxRuntime.execute("System.exit(1)")

        assertEquals(SandboxExecutionStatus.FAILED, result.status)
        assertTrue(!result.errorMessage.isNullOrBlank())
    }

    @Test
    fun `cancels infinite loop on timeout and returns TIMED_OUT status`() {
        val result =
            sandboxRuntime.execute(
                scriptText = "while (true) {}",
                timeout = Duration.ofMillis(150),
            )

        assertEquals(SandboxExecutionStatus.TIMED_OUT, result.status)
        assertTrue(result.errorMessage?.contains("timed out") == true)
    }
}
