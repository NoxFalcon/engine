# 数据模型与迁移规范

## 1. 双 SQLite 库划分

为保持单进程零外部中间件部署，所有持久化数据均落在主目录（`EngineHome`）下的两个 SQLite 文件中（均开启单写连接池 + `WAL` 模式 + `busy_timeout=5000`）：

1. **`<home>/engine.db`**：引擎系统配置与元信息库（迁移目录：`classpath:db/engine`）。
2. **`<home>/data/data.db`**：业务数据库（迁移目录：`classpath:db/data`，在 `engine.db` 迁移完成后执行）。

## 2. `engine.db` 表结构

### `system_info`（系统元信息）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `key` | `TEXT` | `PRIMARY KEY` | 配置或元信息键 |
| `value` | `TEXT` | `NOT NULL` | 对应值 |

## 3. `data/data.db` 表结构

### `accounts`（单用户账户）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `id` | `INTEGER` | `PRIMARY KEY AUTOINCREMENT` | 固定为 `1`（由触发器 `accounts_single_user_insert` 强制限制） |
| `username` | `TEXT` | `NOT NULL UNIQUE` | 登录用户名（初始为 `admin`） |
| `password_hash` | `TEXT` | `NOT NULL` | Argon2id 密码哈希 |
| `created_at` | `INTEGER` | `NOT NULL` | 创建时间（Unix 秒） |

### `sessions`（会话令牌）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `token_hash` | `TEXT` | `PRIMARY KEY` | Bearer 令牌的 SHA-256 十六进制摘要 |
| `created_at` | `INTEGER` | `NOT NULL` | 创建时间（Unix 秒） |
| `expires_at` | `INTEGER` | `NOT NULL` | 过期时间（Unix 秒） |

### `devices`（已注册设备）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `public_key` | `TEXT` | `PRIMARY KEY` | 规范化后的无填充 Base64URL Ed25519 公钥（设备唯一标识） |
| `enc_public_key` | `TEXT` | `NOT NULL` | 规范化后的无填充 Base64URL X25519 加密公钥 |
| `name` | `TEXT` | `NOT NULL` | 设备显示名称 |
| `registered_at` | `INTEGER` | `NOT NULL` | 注册时间（Unix 秒） |
| `updated_at` | `INTEGER` | `NOT NULL` | 更新时间（Unix 秒） |

### `device_enrollment_tokens`（一次性设备注册码）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `token_hash` | `TEXT` | `PRIMARY KEY` | 一次性注册码的 SHA-256 十六进制摘要 |
| `expires_at` | `INTEGER` | `NOT NULL` | 过期时间（Unix 秒） |
| `created_at` | `INTEGER` | `NOT NULL` | 创建时间（Unix 秒） |

### `device_heartbeats`（设备心跳运行信息）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `public_key` | `TEXT` | `PRIMARY KEY` / FK `devices(public_key) ON DELETE CASCADE` | 设备唯一标识（删除设备时级联清理） |
| `os` | `TEXT` | `NOT NULL` | 操作系统名称 |
| `arch` | `TEXT` | `NOT NULL` | CPU 架构 |
| `agent_version` | `TEXT` | `NOT NULL` | `talon` 版本号 |
| `last_seen_at` | `INTEGER` | `NOT NULL` | 最近一次心跳时间（Unix 秒） |

### `device_tasks`（设备原子执行任务）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `task_id` | `TEXT` | `PRIMARY KEY` | 任务唯一标识（UUID） |
| `device_public_key` | `TEXT` | `NOT NULL` / FK `devices(public_key) ON DELETE CASCADE` | 目标设备公钥 |
| `action` | `TEXT` | `NOT NULL` | 动作类型（如 `shell`） |
| `script` | `TEXT` | `NOT NULL` | 脚本内容 |
| `timeout_seconds` | `INTEGER` | `NOT NULL` | 超时时间（秒） |
| `status` | `TEXT` | `NOT NULL` | 任务状态（`PENDING` / `DISPATCHED` / `SUCCEEDED` / `FAILED`） |
| `exit_code` | `INTEGER` | — | 进程退出码 |
| `stdout` | `TEXT` | — | 标准输出 |
| `stderr` | `TEXT` | — | 标准错误输出 |
| `error` | `TEXT` | — | 执行错误描述 |
| `created_at` | `INTEGER` | `NOT NULL` | 创建时间（Unix 秒） |
| `finished_at` | `INTEGER` | — | 完成时间（Unix 秒） |

### `pipelines`（Groovy DSL 流水线定义）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `id` | `TEXT` | `PRIMARY KEY` | 流水线唯一标识（UUID） |
| `name` | `TEXT` | `NOT NULL` | 流水线名称（保存时从脚本 `pipeline { name '...' }` 解析覆盖） |
| `description` | `TEXT` | `NOT NULL DEFAULT ''` | 流水线描述（保存时从脚本 `description '...'` 解析覆盖） |
| `script` | `TEXT` | `NOT NULL` | Groovy 流水线脚本文本 |
| `created_at` | `INTEGER` | `NOT NULL` | 创建时间（Unix 秒） |
| `updated_at` | `INTEGER` | `NOT NULL` | 最近更新时间（Unix 秒） |

### `pipeline_runs`（流水线运行记录）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `run_id` | `TEXT` | `PRIMARY KEY` | 运行实例唯一标识（UUID） |
| `pipeline_id` | `TEXT` | `NOT NULL` | 所属流水线 ID（索引 `idx_pipeline_runs_pipeline_queued`） |
| `status` | `TEXT` | `NOT NULL` | 运行状态（`QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `TIMED_OUT` / `CANCELLED`） |
| `device_public_key` | `TEXT` | — | 匹配到的目标节点 Ed25519 公钥 |
| `workspace_path` | `TEXT` | — | 节点侧预分配工作目录路径 |
| `error_message` | `TEXT` | — | 排队等待提示或失败/取消原因 |
| `duration_ms` | `INTEGER` | — | 总执行耗时（毫秒） |
| `queued_at` | `INTEGER` | `NOT NULL` | 入队时间（Unix 秒） |
| `started_at` | `INTEGER` | — | 开始执行时间（Unix 秒） |
| `finished_at` | `INTEGER` | — | 完成时间（Unix 秒） |

### `pipeline_task_runs`（流水线任务步骤执行日志）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `id` | `TEXT` | `PRIMARY KEY` | 步骤执行记录唯一标识（UUID） |
| `run_id` | `TEXT` | `NOT NULL` / FK `pipeline_runs(run_id) ON DELETE CASCADE` | 所属运行实例 ID（索引 `idx_pipeline_task_runs_run`） |
| `task_name` | `TEXT` | `NOT NULL` | `task('...')` 声明的任务名称 |
| `step_index` | `INTEGER` | `NOT NULL` | 运行内步骤序号（从 `1` 开始递增） |
| `script` | `TEXT` | `NOT NULL` | 用户声明的原始 `sh` 脚本文本 |
| `device_task_id` | `TEXT` | — | 关联下发至设备的 `device_tasks.task_id` |
| `status` | `TEXT` | `NOT NULL` | 步骤状态（`RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED`） |
| `exit_code` | `INTEGER` | — | 进程退出码 |
| `stdout` | `TEXT` | — | 标准输出（运行中由调度器实时叠加内存增量输出） |
| `stderr` | `TEXT` | — | 标准错误输出 |
| `error_message` | `TEXT` | — | 步骤错误描述 |
| `started_at` | `INTEGER` | `NOT NULL` | 开始时间（Unix 秒） |
| `finished_at` | `INTEGER` | — | 完成时间（Unix 秒） |

## 4. Flyway 迁移命名约定

- 所有迁移脚本统一使用 **Unix 秒级时间戳** 作为版本号：`V<unix_seconds>__<description>.sql`。
- 示例：`V1797149144__init_system_info.sql`、`V1797152541__init_accounts.sql`。
- 表与索引创建语句统一使用 `IF NOT EXISTS`，配合 `baselineOnMigrate = true` 平滑兼容已有库。
