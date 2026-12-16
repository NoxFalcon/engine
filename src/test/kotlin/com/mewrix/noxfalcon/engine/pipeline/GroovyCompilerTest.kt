package com.mewrix.noxfalcon.engine.pipeline

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GroovyCompilerTest {
    private val compiler = GroovyCompiler()

    @Test
    fun `compiles basic groovy syntax within whitelist`() {
        val script =
            compiler.compile(
                """
                def sum = 0
                for (n in [1, 2, 3]) {
                    if (n > 1) {
                        sum += n
                    }
                }
                def label = "total=${'$'}{sum}"
                stage('build') {
                    echo(label)
                }
                return sum
                """.trimIndent(),
            )
        assertNotNull(script)
    }

    @Test
    fun `rejects blank and invalid groovy scripts`() {
        assertThrows(GroovyCompileException::class.java) {
            compiler.compile("   ")
        }
        assertThrows(GroovyCompileException::class.java) {
            compiler.compile("def x = [1, 2")
        }
    }

    @Test
    fun `blocks non-whitelisted imports constructors classes and process execution`() {
        val disallowedScripts =
            listOf(
                "import java.io.File\nreturn 1",
                "package com.example\nreturn 1",
                "new java.io.File('secret.txt')",
                "System.exit(1)",
                "Runtime.getRuntime()",
                "Thread.sleep(100)",
                "Class.forName('java.lang.String')",
                "'echo hack'.execute()",
                "'abc'.class",
                "'abc'.metaClass",
            )

        for (script in disallowedScripts) {
            assertThrows(GroovyCompileException::class.java, { compiler.compile(script) }, "Should block: $script")
        }
    }
}
