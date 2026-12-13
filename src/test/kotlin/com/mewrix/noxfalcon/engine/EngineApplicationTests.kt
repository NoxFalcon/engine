package com.mewrix.noxfalcon.engine

import com.mewrix.noxfalcon.engine.bootstrap.EngineHome
import com.mewrix.noxfalcon.engine.bootstrap.EngineHomeConfiguration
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
    lateinit var engineHome: EngineHome

    @Test
    fun contextLoads() {
        assertEquals(tempHomeDir.toAbsolutePath().normalize(), engineHome.path)
    }

    companion object {
        @TempDir
        @JvmStatic
        lateinit var tempHomeDir: Path

        @JvmStatic
        @DynamicPropertySource
        fun registerHome(registry: DynamicPropertyRegistry) {
            registry.add(EngineHomeConfiguration.HOME_ENV) { tempHomeDir.toString() }
        }
    }
}
