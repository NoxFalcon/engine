package com.mewrix.noxfalcon.engine.workflow

import groovy.lang.Binding
import groovy.lang.Closure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GroovyPipelineSandboxTest {
    private val sandbox = GroovyPipelineSandbox()

    @Test
    fun `evaluates safe lambda dsl with injected binding`() {
        val captured = mutableListOf<String>()
        val binding =
            Binding(
                mapOf(
                    "step" to
                        object : Closure<Unit>(this) {
                            @Suppress("unused")
                            fun doCall(
                                name: String,
                                body: Closure<*>,
                            ) {
                                captured.add(name)
                                body.call()
                            }
                        },
                    "echo" to
                        object : Closure<String>(this) {
                            @Suppress("unused")
                            fun doCall(msg: String): String {
                                captured.add(msg)
                                return msg
                            }
                        },
                ),
            )

        val result =
            sandbox.evaluate(
                """
                step('build') {
                    def out = echo('ok')
                    if (out == 'ok') {
                        echo('done')
                    }
                }
                return capturedCount = 2
                """.trimIndent(),
                binding,
            )

        assertEquals(2, result)
        assertEquals(listOf("build", "ok", "done"), captured)
    }

    @Test
    fun `blocks restricted types imports and shell execution`() {
        val maliciousScripts =
            listOf(
                "System.exit(1)",
                "Runtime.getRuntime().exec('whoami')",
                "new java.io.File('secret.txt')",
                "'echo hack'.execute()",
                "import java.lang.Runtime\nRuntime.getRuntime()",
                "Class.forName('java.lang.Runtime')",
            )

        for (script in maliciousScripts) {
            assertThrows(GroovySandboxException::class.java) {
                sandbox.compile(script)
            }
        }
    }
}
