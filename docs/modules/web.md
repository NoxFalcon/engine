# Web 响应与国际化模块（`web` / `i18n`）

## 1. 响应处理流程

```mermaid
sequenceDiagram
    participant Ctrl as 控制器 / GlobalExceptionHandler
    participant Factory as ApiResponseFactory
    participant I18n as I18n (MessageSource)
    participant Advice as ApiResponseStatusAdvice

    Ctrl->>Factory: ok(data) / error(errorCode, args)
    Factory->>I18n: 按 Accept-Language 与 tag 解析消息
    I18n-->>Factory: 返回本地化 message
    Factory-->>Ctrl: 返回 ApiResponse(code, message, data, httpStatus)
    Ctrl-->>Advice: 返回 ApiResponse
    Advice-->>Ctrl: 自动将 httpStatus 写入 HTTP 响应头，JSON 忽略 httpStatus
```

## 2. 设计约定

- **统一响应体 `ApiResponse<out T>`**：包含 `code`（成功固定 `"OK"`，失败为语义化大写下划线错误码）、`message`、`data`；内部携带 `@JsonIgnore` 的 `httpStatus` 供 `ApiResponseStatusAdvice` 自动回写状态码，控制器无需包裹 `ResponseEntity`。提供 `ok`、`created`（HTTP `201`）与 `error` 工厂方法。
- **模块错误码接口 `ApiErrorCode`**：定义 `code`、`httpStatus`、`tag`；通用状态码收敛于 `CommonErrorCode`，各业务模块按需定义自有枚举实现 `ApiErrorCode`（如 `AuthErrorCode`、`DeviceErrorCode`）。
- **全局跨域 `WebCorsConfiguration`**：通过 `WebMvcConfigurer.addCorsMappings("/api/**")` 与 `FilterRegistrationBean` 注册最高优先级（`Ordered.HIGHEST_PRECEDENCE`）`CorsFilter` 协同工作，确保预检请求（`OPTIONS`）以及 `TalonRequestFilter` / `AuthFilter` 返回的 `401` / `413` 响应均携带 CORS 响应头。
- **国际化解析 `I18n`**：基于 Spring `MessageSource` 与 `AcceptHeaderLocaleResolver`，缺省请求头时固定回落英文（`messages.properties`），支持 `Accept-Language: zh-CN`（`messages_zh_CN.properties`）。
- **OpenAPI 契约 `OpenApiConfiguration`**：仅暴露 JSON 端点 `/api/openapi.json`（不引入 Swagger UI），定义 `NoxFalcon Engine API` 元信息与 `bearerAuth` 安全方案，结合 `@Tag`、`@Operation`、`@Schema` 供 `console` 生成与联调使用。
- **全局异常兜底 `GlobalExceptionHandler`**：已禁用 Spring Boot 默认 `/error`；非法请求参数/JSON 返回 `BAD_REQUEST`（400），未命中路由返回 `NOT_FOUND`（404），未预期异常仅在服务端记录日志并统一返回 `INTERNAL_ERROR`（500），不向外暴露异常明细。
