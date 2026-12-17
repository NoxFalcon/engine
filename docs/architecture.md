# 系统架构

## 1. 当前模块拓扑

```mermaid
flowchart LR
    Console["HTTP 客户端 / Console"] --> CorsFilter["web.WebCorsConfiguration (CorsFilter)"]
    Talon["Talon 设备代理"] --> CorsFilter
    CorsFilter --> TalonFilter["device.TalonRequestFilter"]
    TalonFilter --> AuthFilter["auth.AuthFilter"]
    AuthFilter --> AuthController["auth.AuthController"]
    AuthFilter --> DeviceController["device.DeviceController"]
    AuthFilter --> PipelineController["pipeline.PipelineController"]
    TalonFilter --> TalonController["device.TalonController"]
    TalonFilter --> TalonWS["device.TalonWebSocketHandler"]
    DeviceController --> EnrollmentTokenManager["device.EnrollmentTokenManager"]
    DeviceController --> DeviceRegistry["device.DeviceRegistry"]
    TalonController --> EnrollmentTokenManager
    TalonController --> DeviceRegistry
    TalonWS --> DeviceRegistry
    TalonWS --> DeviceHeartbeatMapper["device.DeviceHeartbeatMapper"]
    TalonWS --> DeviceTaskMapper["device.DeviceTaskMapper"]
    DeviceTaskDispatcher["device.DeviceTaskDispatcher"] --> DeviceRegistry
    DeviceTaskDispatcher --> DeviceTaskMapper
    DeviceTaskDispatcher --> TalonWS
    DeviceWorkspaceManager["device.DeviceWorkspaceManager"] --> TalonWS
    PipelineController --> PipelineMapper["pipeline.PipelineMapper"]
    PipelineController --> PipelineDsl["pipeline.PipelineDsl"]
    PipelineController --> PipelineScheduler["pipeline.PipelineScheduler"]
    PipelineCronScheduler["pipeline.PipelineCronScheduler"] --> PipelineMapper
    PipelineCronScheduler --> PipelineDsl
    PipelineCronScheduler --> PipelineScheduler
    PipelineScheduler --> PipelineDsl
    PipelineScheduler --> PipelineSandboxRuntime["pipeline.PipelineSandboxRuntime"]
    PipelineScheduler --> PipelineRunMapper["pipeline.PipelineRunMapper"]
    PipelineScheduler --> DeviceWorkspaceManager
    PipelineScheduler --> DeviceTaskDispatcher
    TalonWS -.->|"DeviceTaskCompletedEvent / DeviceTaskOutputChunkEvent"| DeviceTaskDispatcher
    TalonWS -.->|"DeviceTaskOutputChunkEvent"| PipelineScheduler
    PipelineMapper --> DataDB
    PipelineRunMapper --> DataDB
    DeviceController --> DeviceHeartbeatMapper
    DeviceController --> TalonWS
    EnrollmentTokenManager --> DataDB
    DeviceRegistry --> DataDB
    DeviceHeartbeatMapper --> DataDB
    DeviceTaskMapper --> DataDB
    TalonFilter --> TalonVerifier["device.TalonRequestVerifier"]
    TalonVerifier --> DeviceRegistry
    AuthController --> AccountMapper["account.AccountMapper"]
    AuthController --> SessionManager["session.SessionManager"]
    AuthController --> ApiResponseFactory["web.ApiResponseFactory"]
    DeviceController --> ApiResponseFactory
    PipelineController --> ApiResponseFactory
    TalonController --> ApiResponseFactory
    AuthFilter --> ApiResponseFactory
    TalonFilter --> ApiResponseFactory
    ApiResponseFactory --> I18n["i18n.I18n"]
    AuthController --> StatusAdvice["web.ApiResponseStatusAdvice"]
    DeviceController --> StatusAdvice
    PipelineController --> StatusAdvice
    TalonController --> StatusAdvice
    GlobalEx["web.GlobalExceptionHandler"] --> ApiResponseFactory
    AccountMapper --> DataDB["database.DataDatabase (data/data.db)"]
    SessionManager --> DataDB
    SqliteConfig["storage.SqliteConfiguration (engine.db)"] --> AppContext["AppContext (home / env)"]
    DataDB --> AppContext
    AuthFilter --> AppContext
```

## 2. 模块职责与专项文档

| 模块 | 职责 | 详细文档 |
| --- | --- | --- |
| `AppContext` | 统一初始化与管理主目录（`--home` / `NOXFALCON_HOME`）与运行环境（`--env` / `NOXFALCON_ENV`） | — |
| `storage` | 管理主库 `<home>/engine.db` 数据源，由 Spring Boot Flyway 自动迁移 `db/engine/` | [数据模型与迁移规范](data-model.md) |
| `database` | 在 `engine.db` 就绪后初始化 `<home>/data/data.db`，执行 `db/data/` 迁移并绑定 MyBatis | [数据模型与迁移规范](data-model.md) |
| `account` | 首次启动生成 `admin` 账户（固定 `id = 1`、Argon2id 哈希），初始密码写入 `<home>/secrets/` | [认证与会话模块](modules/auth.md) |
| `session` | 签发 32 字节不透明随机 Bearer 令牌，库内仅存 SHA-256 摘要，支持过期清理与全量吊销 | [认证与会话模块](modules/auth.md) |
| `auth` | `AuthFilter`（`OncePerRequestFilter`）保护 `/api/**`（放行 `/api/v1/auth/login` 与 `/api/v1/talon/`），提供登录、登出与凭据修改接口 | [认证与会话模块](modules/auth.md) |
| `device` | 一次性注册码签发与定时清理、基于 Ed25519/X25519 双公钥的设备注册与 CRUD、WebSocket 长连接、Protobuf 心跳落库、工作目录预分配与内部 Shell 任务下发，以及 `TalonRequestFilter` 时间戳/签名校验 | [设备接入与安全模块](modules/device.md) |
| `pipeline` | Groovy 流水线 DSL 沙箱校验与补全元信息、非阻塞队列调度执行（`PipelineScheduler`）、Cron 定时触发（`PipelineCronScheduler`）、运行中实时日志缓存与 `pipeline_runs` / `pipeline_task_runs` 持久化 | [流水线编排与调度模块](modules/pipeline.md) |
| `i18n` | 基于 `Accept-Language` 解析 `ApiErrorCode.tag`，缺省语言固定回落英文 | [Web 响应与国际化模块](modules/web.md) |
| `web` | 统一响应体 `ApiResponse`、状态码自动回写 `ApiResponseStatusAdvice`、全局异常兜底 `GlobalExceptionHandler` 与 `WebCorsConfiguration` | [Web 响应与国际化模块](modules/web.md) |
