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

## 4. Flyway 迁移命名约定

- 所有迁移脚本统一使用 **Unix 秒级时间戳** 作为版本号：`V<unix_seconds>__<description>.sql`。
- 示例：`V1797149144__init_system_info.sql`、`V1797152541__init_accounts.sql`。
- 表与索引创建语句统一使用 `IF NOT EXISTS`，配合 `baselineOnMigrate = true` 平滑兼容已有库。
