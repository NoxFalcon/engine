# NoxFalcon Engine

**NoxFalcon** 旨在构建一个轻量化、易上手的个人多设备管理与任务下发控制平台。`engine` 作为服务端控制平面与编排引擎，负责多设备接入、任务编排与调度控制。

## 技术栈

- **语言与运行时**：Kotlin `2.4.21` / Java `25`
- **框架与协议**：Spring Boot `4.2.0`（WebMVC、WebSocket、JDBC、OpenAPI）、Protobuf `4.30.2`（`proto/` 子模块挂载 `NoxFalcon/protocol`）
- **数据与迁移**：SQLite（`sqlite-jdbc:3.55.0.0`）、Flyway（Unix 秒时间戳版本）、MyBatis `4.1.0`（纯接口注解 SQL，无 XML）
- **安全与编码规范**：`spring-security-crypto`（Argon2id）+ Spotless（ktlint）

## 模块结构（`com.mewrix.noxfalcon.engine`）

- `AppContext`：应用运行时上下文，统一管理主目录（`--home` / `NOXFALCON_HOME`）与运行环境（`--env` / `NOXFALCON_ENV`）
- `storage/`：主库 `engine.db` 数据源配置
- `database/`：业务库 `data/data.db` 数据源、Flyway 迁移与 MyBatis 会话工厂
- `account/`：单用户 `admin`（`id = 1`）初始化与 `AccountMapper`
- `session/`：不透明随机 Bearer 令牌会话管理（`SessionManager` / `SessionMapper`）
- `auth/`：`AuthFilter` 与登录、登出、凭据修改接口
- `device/`：一次性注册码（`EnrollmentTokenManager`）、设备注册表（`DeviceRegistry`）、`DeviceController`、`TalonController`、`TalonWebSocketHandler`、`DeviceTaskDispatcher`、`DeviceWorkspaceManager`、`DeviceMapper`、`DeviceEnrollmentTokenMapper`、`DeviceHeartbeatMapper`、`DeviceTaskMapper`、`TalonRequestFilter` 与 `TalonRequestVerifier`
- `pipeline/`：Groovy 流水线 DSL 解析与沙箱校验（`GroovyCompiler`、`PipelineDsl`、`PipelineBlockDsl`、`AgentDsl`、`TriggersDsl`、`TasksDsl`）、Jenkins 队列模型调度器（`PipelineScheduler`、`PipelineCronScheduler`）、运行/步骤日志持久化（`PipelineMapper`、`PipelineRunMapper`）与 `PipelineController`
- `i18n/`：基于 `Accept-Language` 请求头的国际化消息解析（`en` / `zh_CN`）
- `web/`：`ApiResponse`、`ApiErrorCode`、`ApiResponseFactory`、`ApiResponseStatusAdvice`、`GlobalExceptionHandler` 与 `WebCorsConfiguration`

## 快速开始

### 1. 构建与校验

```powershell
.\gradlew.bat spotlessCheck test --no-daemon
.\gradlew.bat bootJar -x test --no-daemon
```

### 2. 启动引擎

启动时必须通过 `--home` 参数或 `NOXFALCON_HOME` 环境变量指定主目录（用于存放 `engine.db`、`data/data.db` 与 `secrets/`）；可选通过 `--env` 或 `NOXFALCON_ENV` 指定运行环境（`dev` / `prod`，默认 `dev`）：

```powershell
.\gradlew.bat bootRun --args="--home=.noxfalcon"
```

首次启动会在 `<home>/secrets/admin-initial-password` 生成初始 `admin` 随机密码，并在控制台日志中输出文件路径。接口契约可通过 `GET /api/openapi.json` 获取（非 `prod` 环境可直接访问，`prod` 环境需携带 Bearer 令牌）。

### 3. Docker 与 Docker Compose 启动

```powershell
# 方式 A：下载 Release 独立镜像包导入后启动（仅需 docker-compose.yml）
docker load -i engine-docker-image.tar.gz
docker compose up -d

# 方式 B：基于仓库内 Dockerfile 本地构建镜像
docker build -t ghcr.io/noxfalcon/engine:latest .
docker compose up -d

# 查看初始 admin 密码
docker compose exec engine cat /data/noxfalcon/secrets/admin-initial-password

# 查看运行日志
docker compose logs -f engine
```

## 延伸文档

- [系统架构与模块拓扑](docs/architecture.md)
- [数据模型与迁移规范](docs/data-model.md)
- [认证与会话模块](docs/modules/auth.md)
- [设备接入与安全模块](docs/modules/device.md)
- [流水线编排与调度模块](docs/modules/pipeline.md)
- [Web 响应与国际化模块](docs/modules/web.md)
- [架构决策记录 ADR-0001](docs/adr/0001-architecture-and-storage.md)
