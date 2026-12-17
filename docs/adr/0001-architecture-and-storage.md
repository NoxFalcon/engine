# ADR-0001：轻量化单进程架构与存储选型

- **状态**：已采纳
- **日期**：2026-12-13

## 背景

`NoxFalcon/engine` 旨在提供轻量化的个人多设备管理与任务下发控制能力，追求低运维成本与长期可维护性，不希望引入高运维成本的外部中间件。

## 决策

1. **零外部中间件**：不引入 Redis、MQ 或独立数据库进程；数据库采用嵌入式 SQLite（`engine.db` + `data/data.db`），配合 `WAL` 与单写连接池规避锁冲突。
2. **启动主目录外置**：通过 `--home` 或 `NOXFALCON_HOME` 传入持久化根目录，避免把运行路径与用户密钥写死在 `application.yaml`。
3. **纯 SQL 外置映射（MyBatis 接口注解 + Flyway）**：不使用 JPA/ORM 黑盒，业务代码不内嵌原生 SQL 字符串；表结构演进由 Flyway 按数据库分目录（`db/engine`、`db/data`）与 Unix 时间戳版本管理。
4. **不透明 Bearer 令牌 + 单用户模型**：采用随机令牌 SHA-256 存库方案支持随时吊销与改密踢下线，并通过触发器锁定单用户 `id = 1`。
5. **统一响应与国际化**：禁用 Spring Boot 默认 `/error`，通过 `ApiResponse` + `ApiResponseStatusAdvice` + `GlobalExceptionHandler` + `I18n` 统一接口返回体与错误码契约。

## 影响

- 整个服务端可打包为单 Jar 独立运行，测试使用真实嵌入式 Tomcat 与临时主目录即可完整验证。
- 后续扩展流水线编排引擎与 `talon` 设备接入时，只需沿用现有模块化分包与 `db/data/` 迁移规则演进即可。
