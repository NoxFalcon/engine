package com.mewrix.noxfalcon.engine.pipeline

import groovy.lang.Binding
import groovy.lang.Closure
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ExecutionException

class GroovyRuntimeTest {
    private val runtime = GroovyRuntime(GroovyCompiler())

    @AfterEach
    fun tearDown() {
        runtime.destroy()
    }

    @Test
    fun `executes compiled script on java virtual thread`() {
        var ranOnVirtualThread = false
        val binding =
            Binding(
                mapOf(
                    "probe" to
                        object : Closure<Boolean>(this) {
                            @Suppress("unused")
                            fun doCall(): Boolean {
                                ranOnVirtualThread = Thread.currentThread().isVirtual
                                return ranOnVirtualThread
                            }
                        },
                ),
            )

        val result = runtime.submit("probe()", binding).get()

        assertEquals(true, result)
        assertTrue(ranOnVirtualThread)
    }

    @Test
    fun `propagates compile sandbox violation`() {
        val ex =
            assertThrows(ExecutionException::class.java) {
                runtime.submit("System.exit(1)").get()
            }
        assertInstanceOf(GroovyCompileException::class.java, ex.cause)
    }

    @Test
    fun `runs multiple scripts concurrently on virtual threads`() {
        val f1 = runtime.submit("return 10 + 1")
        val f2 = runtime.submit("return 20 + 2")

        assertEquals(11, f1.get())
        assertEquals(22, f2.get())
    }
}
