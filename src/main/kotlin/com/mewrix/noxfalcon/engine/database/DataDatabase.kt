package com.mewrix.noxfalcon.engine.database

import com.mewrix.noxfalcon.engine.EngineHome
import com.zaxxer.hikari.HikariDataSource
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.jdbc.DataSourceBuilder
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import javax.sql.DataSource

/**
 * 业务数据库配置，结合 `application.yaml` 与引擎主目录初始化空的 `data.db`。
 */
@Configuration
class DataDatabaseConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 基于主目录构建指向 `data.db` 的 Hikari 数据源，并绑定 `spring.datasource.data.hikari` 参数。
     *
     * @param engineHome 已校验的引擎主目录
     * @param properties Spring 数据源基础配置
     * @return `data.db` 的 Hikari 数据源
     */
    @Bean(name = [DataDatabase.DATA_SOURCE_BEAN], destroyMethod = "close")
    @ConfigurationProperties("spring.datasource.data.hikari")
    fun dataDataSource(
        engineHome: EngineHome,
        properties: DataSourceProperties,
    ): HikariDataSource {
        val dbPath = engineHome.resolve(DataDatabase.DB_FILE_NAME)
        log.info("Using data database: {}", dbPath)
        return DataSourceBuilder
            .create()
            .type(HikariDataSource::class.java)
            .apply { properties.driverClassName?.let(::driverClassName) }
            .url("jdbc:sqlite:$dbPath")
            .build()
    }
}

/**
 * 业务数据库访问入口，启动时触发建库并对外提供 `data.db` 的 JDBC 模板。
 */
@Component
class DataDatabase(
    @Qualifier(DATA_SOURCE_BEAN) private val dataSource: DataSource,
) {
    init {
        // 启动时建立一次连接，确保主目录下生成空的 data.db 文件
        dataSource.connection.use { }
    }

    /**
     * 获取操作 `data.db` 的 JDBC 模板。
     *
     * @return `data.db` 的 JDBC 模板
     */
    fun jdbcTemplate(): JdbcTemplate = JdbcTemplate(dataSource)

    companion object {
        const val DB_FILE_NAME = "data.db"
        const val DATA_SOURCE_BEAN = "dataDataSource"
    }
}
