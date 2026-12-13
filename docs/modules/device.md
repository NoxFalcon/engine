# 设备接入与安全模块（`device`）

## 1. 注册与请求校验流程

```mermaid
sequenceDiagram
    participant Console as Console (管理员)
    participant Talon as Talon (设备代理)
    participant Filter as TalonRequestFilter
    participant Ctrl as DeviceController
    participant Tokens as EnrollmentTokenManager
    participant Reg as DeviceRegistry

    Console->>Ctrl: POST /api/v1/devices/tokens (Bearer)
    Ctrl->>Tokens: 签发短期一次性注册码 (SHA-256 内存存储)
    Ctrl-->>Console: 201 Created { token, expiresAt }

    Talon->>Filter: POST /api/v1/devices/register + X-Talon-Timestamp
    Filter->>Filter: 校验时间戳偏移 (<= 300s)
    Filter->>Ctrl: 放行注册请求
    Ctrl->>Reg: 校验 Ed25519 公钥与 X25519 加密公钥 (无填充 Base64URL)
    Ctrl->>Tokens: 原子消费一次性注册码
    Ctrl->>Reg: 以 Ed25519 公钥为主键写入内存注册表
    Ctrl-->>Talon: 201 Created { publicKey, encPublicKey, name, registeredAt }
```

## 2. 核心机制

- **内存一次性注册码（`EnrollmentTokenManager`）**：默认有效期 `600` 秒，内存中仅保存 SHA-256 摘要，校验通过时原子移除防重放并惰性清理过期条目。
- **双公钥身份与加密体系（`DeviceRegistry`）**：
  - 设备不单独生成额外 ID，直接以规范化后的 **Ed25519 公钥（`publicKey`）** 作为唯一标识与后续请求验签凭据；
  - 同步注册 **X25519 公钥（`encPublicKey`）**，用于后续 `engine -> talon` 敏感载荷单向加密；
  - 两种公钥均兼容 32 字节原始公钥与 X.509 SPKI 格式，统一采用 **无填充 Base64URL** 编解码并规范化为 X.509 SPKI 存储（当前暂存内存，未落库）。
- **过滤器统一校验（`TalonRequestFilter` + `TalonRequestVerifier`）**：
  - 拦截 `/api/v1/devices/` 下端点（跳过 `OPTIONS` 预检与管理员签发接口 `/api/v1/devices/tokens`）；
  - 所有 `talon` 请求均校验 `X-Talon-Timestamp`（Unix 秒，允许偏移 `±300` 秒）；
  - 注册后接口额外对请求体执行 **1 MiB 有界缓存**（`CachedBodyHttpServletRequest`，超限返回 `413`），并校验 `X-Talon-Public-Key` 与 `X-Talon-Signature`（无填充 Base64URL，待签名格式为 `<METHOD>\n<PATH>\n<TIMESTAMP>\n<BODY_SHA256_HEX>`）。

## 3. 接口清单

| 接口 | 鉴权 / 校验 | 说明 |
| --- | --- | --- |
| `POST /api/v1/devices/tokens` | 管理员 Bearer | 签发短期有效的一次性设备注册码（`201 Created`） |
| `POST /api/v1/devices/register` | `X-Talon-Timestamp` + 注册码 | `talon` 提交注册码、名称与 Ed25519/X25519 公钥完成注册（`201 Created`） |
