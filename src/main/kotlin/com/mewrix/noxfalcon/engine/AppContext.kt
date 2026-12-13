package com.mewrix.noxfalcon.engine

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import java.nio.file.Files
import java.nio.file.Path

/**
 * 引擎主目录，用于存放持久化配置与运行状态。
 *
 * @property path 已校验且规范化的主目录绝对路径
 */
data class EngineHome(
    val path: Path,
) {
    /**
     * 将相对路径解析为主目录下的规范化路径。
     *
     * @param relative 相对于主目录的路径
     * @return 解析并规范化后的路径
     */
    fun resolve(relative: String): Path = path.resolve(relative).normalize()
}

/**
 * 应用运行环境枚举。
 */
enum class AppEnv {
    DEV,
    PROD,
    ;

    companion object {
        /**
         * 根据原始环境标识解析运行环境，未设置或非 `prod` 时默认视为 `DEV`。
         *
         * @param raw 原始环境字符串
         * @return 解析后的运行环境枚举
         */
        fun parse(raw: String?): AppEnv = if (raw?.trim()?.equals("prod", ignoreCase = true) == true) PROD else DEV
    }
}

/**
 * 应用运行时上下文，统一承载主目录与运行环境信息，避免业务模块直接耦合框架环境 API。
 *
 * @property home 已校验的引擎主目录
 * @property env 当前运行环境
 */
data class AppContext(
    val home: EngineHome,
    val env: AppEnv,
) {
    /**
     * 判断当前是否处于生产环境。
     *
     * @return 生产环境返回 `true`
     */
    fun isProd(): Boolean = env == AppEnv.PROD
}

/**
 * 应用上下文装配配置，统一初始化主目录与运行环境。
 */
@Configuration
class AppContextConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 构建并注册应用运行时上下文 Bean。
     *
     * @param args 应用启动参数
     * @param env 运行环境属性源
     * @return 应用运行时上下文
     */
    @Bean
    fun appContext(
        args: ApplicationArguments,
        env: Environment,
    ): AppContext {
        val home = resolveHome(args, env)
        val appEnv = resolveEnv(args, env)
        log.info("Using engine home directory: {} (env={})", home.path, appEnv)
        return AppContext(home = home, env = appEnv)
    }

    companion object {
        const val HOME_ARG = "home"
        const val HOME_ENV = "NOXFALCON_HOME"
        const val ENV_ARG = "env"
        const val ENV_VAR = "NOXFALCON_ENV"

        /**
         * 解析并校验启动主目录，优先读取 `--home` 参数，其次读取 `NOXFALCON_HOME` 环境变量。
         * 目录不存在时自动创建，路径非法或不可读写时快速失败。
         *
         * @param args 应用启动参数
         * @param env 运行环境属性源
         * @return 已校验的引擎主目录
         */
        fun resolveHome(
            args: ApplicationArguments,
            env: Environment,
        ): EngineHome {
            // 启动参数优先于环境变量，未显式指定则直接失败
            val argPath = args.getOptionValues(HOME_ARG)?.lastOrNull { it.isNotBlank() }
            val envPath = env.getProperty(HOME_ENV)?.takeIf { it.isNotBlank() }
            val rawPath =
                argPath ?: envPath ?: throw IllegalStateException(
                    "Missing required startup home directory. " +
                        "Set --$HOME_ARG=<dir> or $HOME_ENV (e.g. /etc/noxfalcon/).",
                )

            val resolved = Path.of(rawPath.trim()).toAbsolutePath().normalize()
            ensureWritableDirectory(resolved)

            return EngineHome(resolved)
        }

        /**
         * 解析运行环境，优先读取 `--env` 启动参数，其次读取 `NOXFALCON_ENV` 环境变量。
         *
         * @param args 应用启动参数
         * @param env 运行环境属性源
         * @return 解析后的运行环境枚举
         */
        fun resolveEnv(
            args: ApplicationArguments,
            env: Environment,
        ): AppEnv {
            val rawEnv =
                args.getOptionValues(ENV_ARG)?.lastOrNull { it.isNotBlank() }
                    ?: env.getProperty(ENV_VAR)
            return AppEnv.parse(rawEnv)
        }

        /**
         * 确保主目录存在且当前进程具备读写权限，避免运行期落盘失败。
         *
         * @param dir 已规范化的目标主目录路径
         */
        private fun ensureWritableDirectory(dir: Path) {
            if (Files.exists(dir)) {
                check(Files.isDirectory(dir)) {
                    "Home path exists but is not a directory: $dir"
                }
            } else {
                Files.createDirectories(dir)
            }

            check(Files.isReadable(dir) && Files.isWritable(dir)) {
                "Home directory is not readable/writable: $dir"
            }
        }
    }
}
