package com.mewrix.noxfalcon.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.mock.env.MockEnvironment
import java.nio.file.Files
import java.nio.file.Path

class AppContextTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `fails fast when home directory is missing`() {
        val ex =
            assertThrows(IllegalStateException::class.java) {
                AppContextConfiguration.resolveHome(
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
            AppContextConfiguration.resolveHome(
                DefaultApplicationArguments("--home=$target"),
                MockEnvironment(),
            )

        assertEquals(target.toAbsolutePath().normalize(), resolved.path)
        assertTrue(Files.isDirectory(resolved.path))
    }

    @Test
    fun `falls back to env var when startup arg is absent`() {
        val target = tempDir.resolve("from-env")
        val env = MockEnvironment().withProperty(AppContextConfiguration.HOME_ENV, target.toString())

        val resolved =
            AppContextConfiguration.resolveHome(
                DefaultApplicationArguments(),
                env,
            )

        assertEquals(target.toAbsolutePath().normalize(), resolved.path)
    }

    @Test
    fun `startup arg takes precedence over env var`() {
        val argDir = tempDir.resolve("arg")
        val envDir = tempDir.resolve("env")
        val env = MockEnvironment().withProperty(AppContextConfiguration.HOME_ENV, envDir.toString())

        val resolved =
            AppContextConfiguration.resolveHome(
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
                AppContextConfiguration.resolveHome(
                    DefaultApplicationArguments("--home=$file"),
                    MockEnvironment(),
                )
            }
        assertTrue(ex.message!!.contains("not a directory"))
    }

    @Test
    fun `resolves runtime env with startup arg precedence and dev fallback`() {
        assertEquals(
            AppEnv.DEV,
            AppContextConfiguration.resolveEnv(DefaultApplicationArguments(), MockEnvironment()),
        )

        val prodEnv = MockEnvironment().withProperty(AppContextConfiguration.ENV_VAR, "prod")
        assertEquals(
            AppEnv.PROD,
            AppContextConfiguration.resolveEnv(DefaultApplicationArguments(), prodEnv),
        )
        assertEquals(
            AppEnv.DEV,
            AppContextConfiguration.resolveEnv(DefaultApplicationArguments("--env=dev"), prodEnv),
        )
    }
}
