package com.mewrix.noxfalcon.engine.database

import com.mewrix.noxfalcon.engine.AppContext
import com.zaxxer.hikari.HikariDataSource
import org.apache.ibatis.session.SqlSessionFactory
import org.flywaydb.core.Flyway
import org.mybatis.spring.SqlSessionFactoryBean
import org.mybatis.spring.annotation.MapperScan
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.jdbc.DataSourceBuilder
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DependsOn
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.nio.file.Files
import javax.sql.DataSource
import org.apache.ibatis.session.Configuration as MyBatisConfiguration

/**
 * 业务数据库配置，结合 `application.yaml` 与引擎主目录初始化 `data/data.db` 并绑定 MyBatis。
 */
@Configuration
@MapperScan(
    basePackages = [
        "com.mewrix.noxfalcon.engine.account",
        "com.mewrix.noxfalcon.engine.device",
        "com.mewrix.noxfalcon.engine.session",
        "com.mewrix.noxfalcon.engine.workflow",
    ],
    sqlSessionFactoryRef = DataDatabase.SQL_SESSION_FACTORY_BEAN,
)
class DataDatabaseConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 基于主目录构建指向 `data/data.db` 的 Hikari 数据源，并绑定 `spring.datasource.data.hikari` 参数。
     *
     * @param appContext 应用运行时上下文
     * @param properties Spring 数据源基础配置
     * @return `data.db` 的 Hikari 数据源
     */
    @Bean(name = [DataDatabase.DATA_SOURCE_BEAN], destroyMethod = "close")
    @ConfigurationProperties("spring.datasource.data.hikari")
    fun dataDataSource(
        appContext: AppContext,
        properties: DataSourceProperties,
    ): HikariDataSource {
        val dbPath = appContext.home.resolve(DataDatabase.DB_RELATIVE_PATH)
        // 确保 data 子目录存在，避免 SQLite 建库失败并隔离 shm/wal 文件
        Files.createDirectories(dbPath.parent)
        log.info("Using data database: {}", dbPath)
        return DataSourceBuilder
            .create()
            .type(HikariDataSource::class.java)
            .apply { properties.driverClassName?.let(::driverClassName) }
            .url("jdbc:sqlite:$dbPath?foreign_keys=on")
            .build()
    }

    /**
     * 为 `data.db` 构建独立的 MyBatis `SqlSessionFactory`。
     *
     * @param dataSource `data.db` 数据源
     * @return MyBatis 会话工厂
     */
    @Bean(name = [DataDatabase.SQL_SESSION_FACTORY_BEAN])
    fun dataSqlSessionFactory(
        @Qualifier(DataDatabase.DATA_SOURCE_BEAN) dataSource: DataSource,
    ): SqlSessionFactory {
        val configuration =
            MyBatisConfiguration().apply {
                isMapUnderscoreToCamelCase = true
            }
        return requireNotNull(
            SqlSessionFactoryBean()
                .apply {
                    setDataSource(dataSource)
                    setConfiguration(configuration)
                }.`object`,
        )
    }
}

/**
 * 业务数据库访问入口，在 `engine.db` 完成初始化与迁移后执行 `data.db` 迁移。
 */
@Component
@DependsOn("dataSource", "flywayInitializer")
class DataDatabase(
    @Qualifier(DATA_SOURCE_BEAN) private val dataSource: DataSource,
) {
    init {
        // 不把 data.db 的 Flyway 注册为 Spring Bean，避免覆盖主库 engine.db 的 Flyway 自动配置
        Flyway
            .configure()
            .dataSource(dataSource)
            .locations("classpath:db/data")
            .baselineOnMigrate(true)
            .load()
            .migrate()
    }

    /**
     * 获取操作 `data.db` 的 JDBC 模板。
     *
     * @return `data.db` 的 JDBC 模板
     */
    fun jdbcTemplate(): JdbcTemplate = JdbcTemplate(dataSource)

    companion object {
        const val DB_RELATIVE_PATH = "data/data.db"
        const val DATA_SOURCE_BEAN = "dataDataSource"
        const val SQL_SESSION_FACTORY_BEAN = "dataSqlSessionFactory"
    }
}
