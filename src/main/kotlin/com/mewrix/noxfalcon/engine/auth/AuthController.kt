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
    BLANK_PASSWORD_CHANGE(HttpStatus.BAD_REQUEST, "auth.blank_password_change"),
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
 * 修改密码请求载荷。
 *
 * @property oldPassword 原密码
 * @property newPassword 新密码
 */
@Schema(description = "修改密码请求体")
data class ChangePasswordRequest(
    @field:Schema(description = "当前密码", requiredMode = Schema.RequiredMode.REQUIRED)
    val oldPassword: String = "",
    @field:Schema(description = "新密码（至少 8 位）", minLength = 8, requiredMode = Schema.RequiredMode.REQUIRED)
    val newPassword: String = "",
)

/**
 * 修改用户名请求载荷。
 *
 * @property password 当前密码
 * @property newUsername 新用户名
 */
@Schema(description = "修改用户名请求体")
data class ChangeUsernameRequest(
    @field:Schema(description = "当前密码", requiredMode = Schema.RequiredMode.REQUIRED)
    val password: String = "",
    @field:Schema(description = "新用户名", example = "nox", requiredMode = Schema.RequiredMode.REQUIRED)
    val newUsername: String = "",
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
    @Operation(summary = "用户登录", description = "校验用户名与密码，通过后签发 Bearer 会话令牌（默认有效期 7 天）。")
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
        AuthInterceptor.extractBearerToken(authorization)?.let(sessionManager::revoke)
        return responseFactory.ok()
    }

    /**
     * 修改唯一账户（`id = 1`）用户名并吊销全部既有会话。
     *
     * @param request 修改用户名请求体
     * @return 统一成功或失败响应
     */
    @Operation(summary = "修改用户名", description = "校验当前密码后更新唯一账户用户名，并使所有既有会话失效。")
    @SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)
    @PostMapping("/username")
    fun changeUsername(
        @RequestBody request: ChangeUsernameRequest,
    ): ApiResponse<Unit> {
        val newUsername = request.newUsername.trim()
        if (newUsername.isEmpty() || request.password.isEmpty()) {
            return responseFactory.error(AuthErrorCode.BLANK_CREDENTIALS)
        }

        val account = accountMapper.findSingle()
        if (account == null || !passwordEncoder.matches(request.password, account.passwordHash)) {
            return responseFactory.error(AuthErrorCode.INVALID_CREDENTIALS)
        }

        accountMapper.updateUsername(newUsername)
        // 改名后清空所有会话，强制使用新用户名重新认证
        sessionManager.revokeAll()
        return responseFactory.ok()
    }

    /**
     * 修改唯一账户（`id = 1`）密码并吊销全部既有会话。
     *
     * @param request 修改密码请求体
     * @return 统一成功或失败响应
     */
    @Operation(summary = "修改密码", description = "校验当前密码后更新唯一账户密码（至少 8 位），并使所有既有会话失效。")
    @SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)
    @PostMapping("/password")
    fun changePassword(
        @RequestBody request: ChangePasswordRequest,
    ): ApiResponse<Unit> {
        if (request.oldPassword.isEmpty() || request.newPassword.isBlank()) {
            return responseFactory.error(AuthErrorCode.BLANK_PASSWORD_CHANGE)
        }
        if (request.newPassword.length < MIN_PASSWORD_LENGTH) {
            return responseFactory.error(AuthErrorCode.WEAK_PASSWORD)
        }

        val account = accountMapper.findSingle()
        if (account == null || !passwordEncoder.matches(request.oldPassword, account.passwordHash)) {
            return responseFactory.error(AuthErrorCode.INVALID_CREDENTIALS)
        }

        val newHash = requireNotNull(passwordEncoder.encode(request.newPassword))
        accountMapper.updatePasswordHash(newHash)
        // 改密后清空所有会话，强制旧令牌立即失效
        sessionManager.revokeAll()
        return responseFactory.ok()
    }

    companion object {
        private const val MIN_PASSWORD_LENGTH = 8
    }
}
