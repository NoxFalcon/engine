package com.mewrix.noxfalcon.engine.account

import com.mewrix.noxfalcon.engine.AppContext
import com.mewrix.noxfalcon.engine.AppContextConfiguration
import com.mewrix.noxfalcon.engine.database.DataDatabase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files
import java.nio.file.Path

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminAccountTest {
    @Autowired
    lateinit var appContext: AppContext

    @Autowired
    lateinit var accountMapper: AccountMapper

    @Autowired
    lateinit var adminAccountInitializer: AdminAccountInitializer

    @Autowired
    lateinit var dataDatabase: DataDatabase

    @Autowired
    lateinit var passwordEncoder: PasswordEncoder

    @Test
    fun `creates admin account with random password saved under secrets`() {
        val secretFile =
            appContext.home
                .resolve(AdminAccountInitializer.SECRETS_DIR)
                .resolve(AdminAccountInitializer.ADMIN_SECRET_FILE)
        assertTrue(Files.isRegularFile(secretFile))

        val rawPassword = Files.readString(secretFile)
        assertTrue(rawPassword.isNotBlank())

        val storedHash = accountMapper.findPasswordHashByUsername(AdminAccountInitializer.ADMIN_USERNAME)!!

        assertNotEquals(rawPassword, storedHash)
        assertTrue(storedHash.startsWith("\$argon2id\$"))
        assertTrue(passwordEncoder.matches(rawPassword, storedHash))
        assertFalse(passwordEncoder.matches("wrong-password", storedHash))

        // 重复调用初始化不应覆盖已有密码与账号
        adminAccountInitializer.initializeIfAbsent()
        assertEquals(1, accountMapper.count())
        assertEquals(1L, accountMapper.findSingle()?.id)
        assertEquals(rawPassword, Files.readString(secretFile))

        // 数据库触发器与主键约束禁止新增第二个用户
        assertThrows(DataAccessException::class.java) {
            accountMapper.insert("second", storedHash, 0L)
        }
        assertThrows(DataAccessException::class.java) {
            dataDatabase.jdbcTemplate().update(
                "INSERT INTO accounts (id, username, password_hash, created_at) VALUES (2, 'second', ?, 0)",
                storedHash,
            )
        }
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
