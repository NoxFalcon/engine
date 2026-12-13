package com.mewrix.noxfalcon.engine.storage

import com.mewrix.noxfalcon.engine.AppContext
import com.zaxxer.hikari.HikariDataSource
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.jdbc.DataSourceBuilder
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary

/**
 * SQLite 存储配置，结合 `application.yaml` 与引擎主目录初始化 `engine.db`。
 */
@Configuration
class SqliteConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 基于主目录构建指向 `engine.db` 的 Hikari 数据源，并绑定 `spring.datasource.hikari` 参数。
     *
     * @param appContext 应用运行时上下文
     * @param properties Spring 数据源基础配置
     * @return SQLite Hikari 数据源
     */
    @Primary
    @Bean(destroyMethod = "close")
    @ConfigurationProperties("spring.datasource.hikari")
    fun dataSource(
        appContext: AppContext,
        properties: DataSourceProperties,
    ): HikariDataSource {
        val dbPath = appContext.home.resolve(DB_FILE_NAME)
        log.info("Using SQLite database: {}", dbPath)
        return DataSourceBuilder
            .create()
            .type(HikariDataSource::class.java)
            .apply { properties.driverClassName?.let(::driverClassName) }
            .url("jdbc:sqlite:$dbPath")
            .build()
    }

    companion object {
        const val DB_FILE_NAME = "engine.db"
    }
}
