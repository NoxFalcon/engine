package com.mewrix.noxfalcon.engine.bootstrap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.mock.env.MockEnvironment
import java.nio.file.Files
import java.nio.file.Path

class EngineHomeTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `fails fast when home directory is missing`() {
        val ex =
            assertThrows(IllegalStateException::class.java) {
                EngineHomeConfiguration.resolveEngineHome(
                    DefaultApplicationArguments(),
                    MockEnvironment(),
                )
            }
        assertTrue(ex.message!!.contains("--home"))
    }

    @Test
    fun `creates and normalizes directory from startup arg`() {
        val target = tempDir.resolve("nested/noxfalcon")
        val resolved =
            EngineHomeConfiguration.resolveEngineHome(
                DefaultApplicationArguments("--home=$target"),
                MockEnvironment(),
            )

        assertEquals(target.toAbsolutePath().normalize(), resolved.path)
        assertTrue(Files.isDirectory(resolved.path))
    }

    @Test
    fun `falls back to env var when startup arg is absent`() {
        val target = tempDir.resolve("from-env")
        val env = MockEnvironment().withProperty(EngineHomeConfiguration.HOME_ENV, target.toString())

        val resolved =
            EngineHomeConfiguration.resolveEngineHome(
                DefaultApplicationArguments(),
                env,
            )

        assertEquals(target.toAbsolutePath().normalize(), resolved.path)
    }

    @Test
    fun `startup arg takes precedence over env var`() {
        val argDir = tempDir.resolve("arg")
        val envDir = tempDir.resolve("env")
        val env = MockEnvironment().withProperty(EngineHomeConfiguration.HOME_ENV, envDir.toString())

        val resolved =
            EngineHomeConfiguration.resolveEngineHome(
                DefaultApplicationArguments("--home=$argDir"),
                env,
            )

        assertEquals(argDir.toAbsolutePath().normalize(), resolved.path)
    }

    @Test
    fun `fails when path points to an existing regular file`() {
        val file = Files.writeString(tempDir.resolve("not-a-dir"), "data")

        val ex =
            assertThrows(IllegalStateException::class.java) {
                EngineHomeConfiguration.resolveEngineHome(
                    DefaultApplicationArguments("--home=$file"),
                    MockEnvironment(),
                )
            }
        assertTrue(ex.message!!.contains("not a directory"))
    }
}
