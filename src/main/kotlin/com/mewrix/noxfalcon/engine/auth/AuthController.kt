package com.mewrix.noxfalcon.engine.auth

import com.mewrix.noxfalcon.engine.account.AccountMapper
import com.mewrix.noxfalcon.engine.session.SessionManager
import com.mewrix.noxfalcon.engine.web.ApiErrorCode
import com.mewrix.noxfalcon.engine.web.ApiResponse
import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import com.mewrix.noxfalcon.engine.web.OpenApiConfiguration
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 认证模块错误码定义。
 *
 * @property httpStatus 对应的 HTTP 状态码
 * @property tag 国际化消息标签键
 */
enum class AuthErrorCode(
    override val httpStatus: HttpStatus,
    override val tag: String,
) : ApiErrorCode {
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "auth.unauthorized"),
    BLANK_CREDENTIALS(HttpStatus.BAD_REQUEST, "auth.blank_credentials"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "auth.invalid_credentials"),
    EMPTY_CREDENTIALS_UPDATE(HttpStatus.BAD_REQUEST, "auth.empty_credentials_update"),
    INVALID_CURRENT_PASSWORD(HttpStatus.BAD_REQUEST, "auth.invalid_current_password"),
    WEAK_PASSWORD(HttpStatus.BAD_REQUEST, "auth.weak_password"),
    ;

    override val code: String
        get() = name
}

/**
 * 登录请求载荷。
 *
 * @property username 用户名
 * @property password 明文密码
 */
@Schema(description = "登录请求体")
data class LoginRequest(
    @field:Schema(description = "登录用户名", example = "admin", requiredMode = Schema.RequiredMode.REQUIRED)
    val username: String = "",
    @field:Schema(description = "登录密码", requiredMode = Schema.RequiredMode.REQUIRED)
    val password: String = "",
)

/**
 * 登录成功返回的会话令牌信息。
 *
 * @property token Bearer 会话令牌
 * @property expiresAt 过期时间（Unix 秒）
 */
@Schema(description = "登录成功响应数据")
data class LoginResponse(
    @field:Schema(description = "Bearer 会话令牌")
    val token: String,
    @field:Schema(description = "令牌过期时间（Unix 秒级时间戳）", example = "1797757600")
    val expiresAt: Long,
)

/**
 * 修改账户凭据请求载荷（新用户名与新密码留空则保持不变，但不可同时为空）。
 *
 * @property currentPassword 当前密码
 * @property newUsername 新用户名（留空或省略则保持不变）
 * @property newPassword 新密码（至少 8 位，留空或省略则保持不变）
 */
@Schema(description = "修改账户凭据请求体")
data class UpdateCredentialsRequest(
    @field:Schema(description = "当前密码", requiredMode = Schema.RequiredMode.REQUIRED)
    val currentPassword: String = "",
    @field:Schema(description = "新用户名（留空或省略则保持不变）", example = "nox")
    val newUsername: String? = null,
    @field:Schema(description = "新密码（至少 8 位，留空或省略则保持不变）", minLength = 8)
    val newPassword: String? = null,
)

/**
 * 当前登录用户信息响应载荷。
 *
 * @property username 当前用户名
 */
@Schema(description = "当前登录用户信息响应数据")
data class CurrentUserResponse(
    @field:Schema(description = "当前登录用户名", example = "admin")
    val username: String,
)

/**
 * 认证接口控制器，提供登录、登出与凭据修改能力。
 */
@Tag(name = "Auth", description = "单用户认证、会话与凭据管理接口")
@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val accountMapper: AccountMapper,
    private val passwordEncoder: PasswordEncoder,
    private val sessionManager: SessionManager,
    private val responseFactory: ApiResponseFactory,
) {
    /**
     * 校验账户密码并签发会话令牌。
     *
     * @param request 登录请求体
     * @return 成功返回令牌与过期时间，失败返回本地化错误响应
     */
    @Operation(summary = "用户登录", description = "校验用户名与密码，通过后签发 Bearer 会话令牌（30 分钟滑动过期）。")
    @PostMapping("/login")
    fun login(
        @RequestBody request: LoginRequest,
    ): ApiResponse<LoginResponse> {
        val username = request.username.trim()
        if (username.isEmpty() || request.password.isEmpty()) {
            return responseFactory.error(AuthErrorCode.BLANK_CREDENTIALS)
        }

        val storedHash = accountMapper.findPasswordHashByUsername(username)
        if (storedHash == null || !passwordEncoder.matches(request.password, storedHash)) {
            return responseFactory.error(AuthErrorCode.INVALID_CREDENTIALS)
        }

        val issued = sessionManager.createSession()
        return responseFactory.ok(LoginResponse(token = issued.token, expiresAt = issued.expiresAt))
    }

    /**
     * 获取当前已认证的唯一账户用户名。
     *
     * @return 当前用户信息响应
     */
    @Operation(
        summary = "获取当前登录用户",
        description = "校验当前请求的 Bearer 会话令牌并返回当前用户名，常用于前端刷新时校验登录态。",
    )
    @SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)
    @GetMapping("/me")
    fun me(): ApiResponse<CurrentUserResponse> {
        val account =
            accountMapper.findSingle()
                ?: return responseFactory.error(AuthErrorCode.UNAUTHORIZED)
        return responseFactory.ok(CurrentUserResponse(username = account.username))
    }

    /**
     * 吊销当前请求的 Bearer 会话令牌。
     *
     * @param authorization `Authorization` 请求头
     * @return 统一成功响应
     */
    @Operation(summary = "退出登录", description = "吊销当前请求携带的 Bearer 会话令牌。")
    @SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)
    @PostMapping("/logout")
    fun logout(
        @Parameter(hidden = true)
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authorization: String?,
    ): ApiResponse<Unit> {
        AuthFilter.extractBearerToken(authorization)?.let(sessionManager::revoke)
        return responseFactory.ok()
    }

    /**
     * 更新唯一账户（`id = 1`）的用户名与/或密码，并吊销全部既有会话。
     *
     * @param request 修改凭据请求体
     * @return 统一成功或失败响应
     */
    @Operation(
        summary = "修改账户凭据",
        description = "校验当前密码后按需更新用户名或密码（留空则保持不变，不可同时为空），并使所有既有会话失效。",
    )
    @SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)
    @PatchMapping("/credentials")
    fun updateCredentials(
        @RequestBody request: UpdateCredentialsRequest,
    ): ApiResponse<Unit> {
        val targetUsername = request.newUsername?.trim()?.takeIf { it.isNotEmpty() }
        val targetPassword = request.newPassword?.takeIf { it.isNotBlank() }

        if (request.currentPassword.isEmpty() || (targetUsername == null && targetPassword == null)) {
            return responseFactory.error(AuthErrorCode.EMPTY_CREDENTIALS_UPDATE)
        }
        if (targetPassword != null && targetPassword.length < MIN_PASSWORD_LENGTH) {
            return responseFactory.error(AuthErrorCode.WEAK_PASSWORD)
        }

        val account = accountMapper.findSingle()
        if (account == null || !passwordEncoder.matches(request.currentPassword, account.passwordHash)) {
            return responseFactory.error(AuthErrorCode.INVALID_CURRENT_PASSWORD)
        }

        val newHash = targetPassword?.let { requireNotNull(passwordEncoder.encode(it)) }
        accountMapper.updateCredentials(username = targetUsername, passwordHash = newHash)
        // 凭据变更后清空所有会话，强制重新认证
        sessionManager.revokeAll()
        return responseFactory.ok()
    }

    companion object {
        private const val MIN_PASSWORD_LENGTH = 8
    }
}
