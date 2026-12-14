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

### `workflows`（节点式工作流定义）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `id` | `TEXT` | `PRIMARY KEY` | 工作流唯一标识（UUID） |
| `name` | `TEXT` | `NOT NULL` | 工作流名称 |
| `description` | `TEXT` | — | 工作流描述 |
| `nodes_json` | `TEXT` | `NOT NULL` | 节点数组 JSON（含节点类型、坐标、参数与禁用标记） |
| `edges_json` | `TEXT` | `NOT NULL` | 有向边数组 JSON（`source` / `target` 及端口标识） |
| `active` | `INTEGER` | `NOT NULL DEFAULT 1` | 全局启停状态（`1` 启用 / `0` 停用，停用时不调度定时触发器） |
| `created_at` | `INTEGER` | `NOT NULL` | 创建时间（Unix 秒） |
| `updated_at` | `INTEGER` | `NOT NULL` | 最近更新时间（Unix 秒） |

### `workflow_runs`（工作流运行记录）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `run_id` | `TEXT` | `PRIMARY KEY` | 运行实例唯一标识（UUID） |
| `workflow_id` | `TEXT` | `NOT NULL` / FK `workflows(id) ON DELETE CASCADE` | 所属工作流 ID（删除工作流时级联清理） |
| `run_number` | `INTEGER` | — | 工作流内递增运行序号（`1, 2, ...`） |
| `run_name` | `TEXT` | — | 单次运行名称（未指定时默认 `#<run_number>`） |
| `status` | `TEXT` | `NOT NULL` | 运行状态（`RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED`） |
| `error` | `TEXT` | — | 失败摘要信息 |
| `started_at` | `INTEGER` | `NOT NULL` | 开始时间（Unix 秒） |
| `finished_at` | `INTEGER` | — | 完成时间（Unix 秒） |

### `workflow_node_runs`（工作流节点执行明细）

| 字段 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| `run_id` | `TEXT` | `NOT NULL` / FK `workflow_runs(run_id) ON DELETE CASCADE` | 所属运行实例 ID（与 `node_id` 组成复合主键） |
| `node_id` | `TEXT` | `NOT NULL` | 画布节点 ID |
| `node_type` | `TEXT` | `NOT NULL` | 节点类型（如 `trigger.manual`、`device.shell`） |
| `task_id` | `TEXT` | 索引 `idx_workflow_node_runs_task_id` | 关联的 `device_tasks.task_id`（设备执行类节点） |
| `status` | `TEXT` | `NOT NULL` | 节点状态（`PENDING` / `RUNNING` / `SUCCEEDED` / `FAILED` / `SKIPPED`） |
| `output_json` | `TEXT` | — | 节点输出 JSON（如 `exitCode`、`stdout`、`stderr`） |
| `error` | `TEXT` | — | 节点执行错误信息 |
| `started_at` | `INTEGER` | — | 节点开始时间（Unix 秒） |
| `finished_at` | `INTEGER` | — | 节点完成时间（Unix 秒） |

## 4. Flyway 迁移命名约定

- 所有迁移脚本统一使用 **Unix 秒级时间戳** 作为版本号：`V<unix_seconds>__<description>.sql`。
- 示例：`V1797149144__init_system_info.sql`、`V1797152541__init_accounts.sql`。
- 表与索引创建语句统一使用 `IF NOT EXISTS`，配合 `baselineOnMigrate = true` 平滑兼容已有库。
