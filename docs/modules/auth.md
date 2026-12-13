# 认证与会话模块（`account` / `session` / `auth`）

## 1. 认证与鉴权流程

```mermaid
sequenceDiagram
    participant C as 客户端
    participant I as AuthFilter
    participant Ctrl as AuthController
    participant S as SessionManager

    C->>I: 请求受保护接口 (Authorization: Bearer ...)
    I->>S: 校验令牌 SHA-256 与有效期
    alt 令牌缺失、无效或已过期
        I-->>C: HTTP 401 ApiResponse(code="UNAUTHORIZED")
    else 令牌有效
        I->>Ctrl: 放行请求
        Ctrl-->>C: 返回 ApiResponse
    end
```

## 2. 核心机制

- **单用户初始化**：首次启动时 `AdminAccountInitializer` 在 `data/data.db` 创建 `id = 1` 的 `admin` 账户，生成 20 位随机初始密码并以 Argon2id 哈希落库，同时将初始明文写入 `<home>/secrets/admin-initial-password`。
- **不透明令牌会话**：`SessionManager` 签发 32 字节随机令牌（默认 30 分钟滑动过期，每次鉴权通过自动顺延），数据库仅保存 SHA-256 摘要；校验时惰性清理过期记录。
- **鉴权过滤**：`AuthFilter`（`OncePerRequestFilter`，`Ordered.HIGHEST_PRECEDENCE + 20`）拦截 `/api/**`（放行 `OPTIONS` 预检、`/api/v1/auth/login` 与 `/api/v1/talon/`；非 `prod` 环境放行 `/api/openapi.json`，`prod` 环境需鉴权），从 `Authorization: Bearer <token>` 提取令牌校验，并通过 `LocaleResolver` 解析请求语言返回本地化 `401`。
- **既有会话失效**：退出登录仅吊销当前令牌；调用 `PATCH /api/v1/auth/credentials` 更新用户名或密码成功后调用 `revokeAll()` 清空全部会话。

## 3. 接口清单

| 接口 | 鉴权 | 说明 |
| --- | --- | --- |
| `POST /api/v1/auth/login` | 公开 | 校验用户名密码并签发 Bearer 令牌 |
| `GET /api/v1/auth/me` | Bearer | 校验当前令牌并返回登录用户名 |
| `POST /api/v1/auth/logout` | Bearer | 吊销当前请求携带的令牌 |
| `PATCH /api/v1/auth/credentials` | Bearer | 校验当前密码后按需更新 `id = 1` 用户名或密码（留空保持不变，不可同时为空）并清空全部会话 |
