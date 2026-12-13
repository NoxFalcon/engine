package com.mewrix.noxfalcon.engine.bootstrap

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

@Configuration
class EngineHomeConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 注册引擎主目录 Bean，并在启动时输出当前生效路径。
     *
     * @param args 应用启动参数
     * @param env Spring 运行环境
     * @return 已校验的引擎主目录
     */
    @Bean
    fun engineHome(
        args: ApplicationArguments,
        env: Environment,
    ): EngineHome =
        resolveEngineHome(args, env).also {
            log.info("Using engine home directory: {}", it.path)
        }

    companion object {
        const val HOME_ARG = "home"
        const val HOME_ENV = "NOXFALCON_HOME"

        /**
         * 解析并校验启动主目录，优先读取 `--home` 参数，其次读取 `NOXFALCON_HOME` 环境变量。
         * 目录不存在时自动创建，路径非法或不可读写时快速失败。
         *
         * @param args 应用启动参数
         * @param env Spring 运行环境
         * @return 已校验的引擎主目录
         */
        fun resolveEngineHome(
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
