package com.mewrix.noxfalcon.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Path

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EngineApplicationTests {
    @Autowired
    lateinit var appContext: AppContext

    @Test
    fun contextLoads() {
        assertEquals(tempHomeDir.toAbsolutePath().normalize(), appContext.home.path)
    }

    companion object {
        @TempDir
        @JvmStatic
        lateinit var tempHomeDir: Path

        @JvmStatic
        @DynamicPropertySource
        fun registerHome(registry: DynamicPropertyRegistry) {
            registry.add(AppContextConfiguration.HOME_ENV) { tempHomeDir.toString() }
        }
    }
}
