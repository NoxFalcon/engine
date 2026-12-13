# 系统架构

## 1. 当前模块拓扑

```mermaid
flowchart LR
    Client["HTTP 客户端 / Console"] --> AuthInterceptor["auth.AuthInterceptor"]
    AuthInterceptor --> AuthController["auth.AuthController"]
    AuthController --> AccountMapper["account.AccountMapper"]
    AuthController --> SessionManager["session.SessionManager"]
    AuthController --> ApiResponseFactory["web.ApiResponseFactory"]
    AuthInterceptor --> ApiResponseFactory
    ApiResponseFactory --> I18n["i18n.I18n"]
    AuthController --> StatusAdvice["web.ApiResponseStatusAdvice"]
    GlobalEx["web.GlobalExceptionHandler"] --> ApiResponseFactory
    AccountMapper --> DataDB["database.DataDatabase (data/data.db)"]
    SessionManager --> DataDB
    SqliteConfig["storage.SqliteConfiguration (engine.db)"] --> AppContext["AppContext (home / env)"]
    DataDB --> AppContext
    AuthInterceptor --> AppContext
```

## 2. 模块职责与专项文档

| 模块 | 职责 | 详细文档 |
| --- | --- | --- |
| `AppContext` | 统一初始化与管理主目录（`--home` / `NOXFALCON_HOME`）与运行环境（`--env` / `NOXFALCON_ENV`） | — |
| `storage` | 管理主库 `<home>/engine.db` 数据源，由 Spring Boot Flyway 自动迁移 `db/engine/` | [数据模型与迁移规范](data-model.md) |
| `database` | 在 `engine.db` 就绪后初始化 `<home>/data/data.db`，执行 `db/data/` 迁移并绑定 MyBatis | [数据模型与迁移规范](data-model.md) |
| `account` | 首次启动生成 `admin` 账户（固定 `id = 1`、Argon2id 哈希），初始密码写入 `<home>/secrets/` | [认证与会话模块](modules/auth.md) |
| `session` | 签发 32 字节不透明随机 Bearer 令牌，库内仅存 SHA-256 摘要，支持过期清理与全量吊销 | [认证与会话模块](modules/auth.md) |
| `auth` | `AuthInterceptor` 保护 `/api/**`（放行 `/api/v1/auth/login`），提供登录、登出、改密、改名接口 | [认证与会话模块](modules/auth.md) |
| `i18n` | 基于 `Accept-Language` 解析 `ApiErrorCode.tag`，缺省语言固定回落英文 | [Web 响应与国际化模块](modules/web.md) |
| `web` | 统一响应体 `ApiResponse`、状态码自动回写 `ApiResponseStatusAdvice` 与全局异常兜底 `GlobalExceptionHandler` | [Web 响应与国际化模块](modules/web.md) |
