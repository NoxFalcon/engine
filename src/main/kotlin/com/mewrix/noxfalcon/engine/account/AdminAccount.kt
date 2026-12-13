package com.mewrix.noxfalcon.engine.account

import com.mewrix.noxfalcon.engine.AppContext
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DependsOn
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.security.SecureRandom
import java.time.Instant

/**
 * 账户密码编码器配置，采用 Argon2id 算法。
 */
@Configuration
class AccountSecurityConfiguration {
    /**
     * 注册基于 Argon2id 的密码编码器。
     *
     * @return Argon2id 密码编码器
     */
    @Bean
    fun passwordEncoder(): PasswordEncoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8()
}

/**
 * 单用户账户初始化组件，负责在 `data.db` 建表并创建初始 `admin` 账户。
 */
@Component
@DependsOn("dataDatabase")
class AdminAccountInitializer(
    private val appContext: AppContext,
    private val accountMapper: AccountMapper,
    private val passwordEncoder: PasswordEncoder,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val random = SecureRandom()

    init {
        initializeIfAbsent()
    }

    /**
     * 在尚无账户时创建随机密码的 `admin` 账户。
     */
    final fun initializeIfAbsent() {
        // 仅在首次初始化（无任何账户）时创建 admin，避免重启覆盖已有密码
        if (accountMapper.count() > 0) {
            return
        }

        val initialPassword = generateRandomPassword()
        val passwordHash = requireNotNull(passwordEncoder.encode(initialPassword))
        accountMapper.insert(
            username = ADMIN_USERNAME,
            passwordHash = passwordHash,
            createdAt = Instant.now().epochSecond,
        )

        val secretFile = writeSecretFile(initialPassword)
        log.info("Created initial admin account; initial password saved at: {}", secretFile)
    }

    /**
     * 生成高熵随机初始密码（仅包含大小写字母与数字，便于复制）。
     *
     * @return 随机明文密码
     */
    private fun generateRandomPassword(): String {
        val chars = CharArray(PASSWORD_LENGTH)
        for (i in chars.indices) {
            chars[i] = PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.length)]
        }
        return String(chars)
    }

    /**
     * 将初始密码写入主目录 `secrets` 子目录，并在支持的系统上收窄为仅所有者可读写。
     *
     * @param password 初始明文密码
     * @return 保存密码的文件绝对路径
     */
    private fun writeSecretFile(password: String): Path {
        val secretsDir = appContext.home.resolve(SECRETS_DIR)
        Files.createDirectories(secretsDir)

        val secretFile = secretsDir.resolve(ADMIN_SECRET_FILE)
        Files.writeString(secretFile, password)
        restrictPermissionsIfPosix(secretFile)
        return secretFile
    }

    /**
     * 在支持 POSIX 权限的文件系统上将密钥文件设为 `0600`。
     *
     * @param file 目标密钥文件
     */
    private fun restrictPermissionsIfPosix(file: Path) {
        if (!Files.getFileStore(file).supportsFileAttributeView("posix")) {
            return
        }
        val ownerOnly = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
        Files.setPosixFilePermissions(file, ownerOnly)
    }

    companion object {
        const val ADMIN_USERNAME = "admin"
        const val SECRETS_DIR = "secrets"
        const val ADMIN_SECRET_FILE = "admin-initial-password"
        private const val PASSWORD_LENGTH = 20
        private const val PASSWORD_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
    }
}
