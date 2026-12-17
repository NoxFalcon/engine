# 设备接入与安全模块（`device`）

## 1. 注册与请求校验流程

```mermaid
sequenceDiagram
    participant Console as Console (管理员)
    participant Talon as Talon (设备代理)
    participant Filter as TalonRequestFilter
    participant DevCtrl as DeviceController
    participant TalonCtrl as TalonController
    participant Tokens as EnrollmentTokenManager
    participant Reg as DeviceRegistry

    Console->>DevCtrl: POST /api/v1/devices/tokens (Bearer)
    DevCtrl->>Tokens: 签发短期一次性注册码 (SHA-256 写入 data.db)
    DevCtrl-->>Console: 201 Created { token, expiresAt }

    Talon->>Filter: POST /api/v1/talon/register + X-Talon-Timestamp
    Filter->>Filter: 校验时间戳偏移 (<= 300s)
    Filter->>TalonCtrl: 放行注册请求
    TalonCtrl->>Reg: 校验 Ed25519 公钥与 X25519 加密公钥 (无填充 Base64URL)
    TalonCtrl->>Tokens: 原子消费一次性注册码 (DELETE)
    TalonCtrl->>Reg: 以 Ed25519 公钥为主键写入 data.db
    TalonCtrl-->>Talon: 201 Created { publicKey, encPublicKey, name, registeredAt }
```

## 2. 核心机制

- **一次性注册码与定时清理（`EnrollmentTokenManager`）**：默认有效期 `600` 秒，`data.db` 仅保存 SHA-256 摘要；兑换时通过 `DELETE ... WHERE token_hash = ... AND expires_at > ...` 原子消费防重放，并配合 `@Scheduled` 每 5 分钟定时清理过期记录。
- **双公钥身份与加密体系（`DeviceRegistry`）**：
  - 设备不单独生成额外 ID，直接以规范化后的 **Ed25519 公钥（`publicKey`）** 作为 `devices` 表主键与后续请求验签凭据；
  - 同步注册 **X25519 公钥（`encPublicKey`）**，用于后续 `engine -> talon` 敏感载荷单向加密；
  - 两种公钥均兼容 32 字节原始公钥与 X.509 SPKI 格式，统一采用 **无填充 Base64URL** 编解码并规范化为 X.509 SPKI 落库 `data.db`。
- **过滤器统一校验（`TalonRequestFilter` + `TalonRequestVerifier`）**：
  - 仅拦截 `/api/v1/talon/` 下端点（跳过 `OPTIONS` 预检），与管理员 `/api/v1/devices` 路由彻底隔离；
  - 所有 `talon` 请求均校验 `X-Talon-Timestamp`（Unix 秒，允许偏移 `±300` 秒）；
  - 注册后接口（非 `/api/v1/talon/register`）额外对请求体执行 **1 MiB 有界缓存**（`CachedBodyHttpServletRequest`，超限返回 `413`），并校验 `X-Talon-Public-Key` 与 `X-Talon-Signature`（无填充 Base64URL，待签名格式为 `<METHOD>\n<PATH>\n<TIMESTAMP>\n<BODY_SHA256_HEX>`）。
- **WebSocket 长连接与心跳持久化（`TalonWebSocketHandler` + `DeviceHeartbeatMapper`）**：开放 `/api/v1/talon/ws`，握手阶段经 `TalonRequestFilter` 验签放行后绑定设备公钥，维护在线 `WebSocketSession` 映射表（支持重连替换旧连接与精确断连清理）；连接建立后解析来自 `proto/` 子模块的 Protobuf `TalonFrame`（`v1`）二进制帧，收到 `Heartbeat` 时将 `os`、`arch`、`agentVersion` 与 `lastSeenAt` 落库 `device_heartbeats` 并回传 `HeartbeatAck`。
- **内部 Shell 任务下发、工作目录预分配与回执（`DeviceTaskDispatcher` + `DeviceWorkspaceManager` + `DeviceTaskMapper`）**：由 `pipeline` 调度层在执行前通过 `DeviceWorkspaceManager.prepareWorkspace` 发送 `PrepareWorkspaceRequest` 预分配节点工作目录，再调用 `DeviceTaskDispatcher.dispatchShellAndWait` 向在线设备发送 `ExecuteShellRequest`（不暴露外部 `POST` 接口），或调用 `cancelTask` 下发 `CancelTaskRequest` 中止运行中任务；执行过程中收到 `ExecuteShellOutputChunk` 帧时校验任务归属后发布 `DeviceTaskOutputChunkEvent` 给 `PipelineScheduler` 缓存实时日志；收到 `ExecuteShellResult` 后原子回写终态（`SUCCEEDED`/`FAILED`）与完整输出到 `device_tasks`，并发布 `DeviceTaskCompletedEvent` 唤醒异步等待中的调度步骤。

## 3. 接口清单

| 接口 | 鉴权 / 校验 | 说明 |
| --- | --- | --- |
| `GET /api/v1/devices` | 管理员 Bearer | 按注册时间倒序返回已注册设备列表（`id`、`name`、`online`） |
| `GET /api/v1/devices/{id}` | 管理员 Bearer | 按设备唯一标识查询设备详情（`id`、`name`、`online`、`registeredAt`、`os`、`arch`、`agentVersion`、`lastSeenAt`） |
| `DELETE /api/v1/devices/{id}` | 管理员 Bearer | 按设备唯一标识移除已注册设备（级联清理心跳记录） |
| `POST /api/v1/devices/tokens` | 管理员 Bearer | 签发短期有效的一次性设备注册码（`201 Created`） |
| `POST /api/v1/talon/register` | `X-Talon-Timestamp` + 注册码 | `talon` 提交注册码、名称与 Ed25519/X25519 公钥完成注册（`201 Created`） |
| `WS /api/v1/talon/ws` | `X-Talon-Timestamp` + Ed25519 签名 | `talon` 建立持久化 WebSocket 长连接并收发 Protobuf `TalonFrame` 心跳帧 |
