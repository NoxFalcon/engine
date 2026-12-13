package com.mewrix.noxfalcon.engine.auth

import com.mewrix.noxfalcon.engine.account.AccountMapper
import com.mewrix.noxfalcon.engine.i18n.I18n
import com.mewrix.noxfalcon.engine.session.SessionManager
import com.mewrix.noxfalcon.engine.web.ApiErrorCode
import com.mewrix.noxfalcon.engine.web.ApiResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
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
data class LoginRequest(
    val username: String = "",
    val password: String = "",
)

/**
 * 登录成功返回的会话令牌信息。
 *
 * @property token Bearer 会话令牌
 * @property expiresAt 过期时间（Unix 秒）
 */
data class LoginResponse(
    val token: String,
    val expiresAt: Long,
)

/**
 * 认证接口控制器，提供登录与退出登录能力。
 */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val accountMapper: AccountMapper,
    private val passwordEncoder: PasswordEncoder,
    private val sessionManager: SessionManager,
    private val i18n: I18n,
) {
    /**
     * 校验账户密码并签发会话令牌。
     *
     * @param request 登录请求体
     * @return 成功返回令牌与过期时间，失败返回本地化错误响应
     */
    @PostMapping("/login")
    fun login(
        @RequestBody request: LoginRequest,
    ): ResponseEntity<ApiResponse<*>> {
        val username = request.username.trim()
        if (username.isEmpty() || request.password.isEmpty()) {
            val error = AuthErrorCode.BLANK_CREDENTIALS
            return ResponseEntity
                .status(error.httpStatus)
                .body(ApiResponse.error(error, i18n.getMessage(error)))
        }

        val storedHash = accountMapper.findPasswordHashByUsername(username)
        if (storedHash == null || !passwordEncoder.matches(request.password, storedHash)) {
            val error = AuthErrorCode.INVALID_CREDENTIALS
            return ResponseEntity
                .status(error.httpStatus)
                .body(ApiResponse.error(error, i18n.getMessage(error)))
        }

        val issued = sessionManager.createSession()
        return ResponseEntity.ok(
            ApiResponse.ok(
                data = LoginResponse(token = issued.token, expiresAt = issued.expiresAt),
                message = i18n.getMessage("common.ok"),
            ),
        )
    }

    /**
     * 吊销当前请求的 Bearer 会话令牌。
     *
     * @param authorization `Authorization` 请求头
     * @return 统一成功响应
     */
    @PostMapping("/logout")
    fun logout(
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authorization: String?,
    ): ResponseEntity<ApiResponse<Unit>> {
        AuthInterceptor.extractBearerToken(authorization)?.let(sessionManager::revoke)
        return ResponseEntity.ok(ApiResponse.ok(i18n.getMessage("common.ok")))
    }
}
