package com.mewrix.noxfalcon.engine.auth

import com.mewrix.noxfalcon.engine.AppContext
import com.mewrix.noxfalcon.engine.session.SessionManager
import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.LocaleResolver
import tools.jackson.databind.ObjectMapper

/**
 * 基于 `Authorization: Bearer <token>` 请求头的接口鉴权过滤器，保护 `/api/` 下管理员接口。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
class AuthFilter(
    private val sessionManager: SessionManager,
    private val appContext: AppContext,
    private val objectMapper: ObjectMapper,
    private val responseFactory: ApiResponseFactory,
    private val localeResolver: LocaleResolver,
) : OncePerRequestFilter() {
    /**
     * 跳过非 `/api/` 路径、CORS 预检请求、`/api/v1/talon/` 设备通道、登录接口以及非生产环境 OpenAPI 文档端点。
     *
     * @param request 当前 HTTP 请求
     * @return 不需要鉴权返回 `true`
     */
    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        if (HttpMethod.OPTIONS.matches(request.method)) {
            return true
        }
        val uri = request.requestURI
        if (!uri.startsWith(API_PREFIX)) {
            return true
        }
        if (uri == LOGIN_PATH || uri.startsWith(TALON_PREFIX)) {
            return true
        }
        // 非生产环境放行 OpenAPI 文档端点，生产环境必须携带令牌访问
        return !appContext.isProd() && uri == OPENAPI_PATH
    }

    /**
     * 校验请求携带的 Bearer 令牌，未认证请求直接返回 401。
     *
     * @param request 当前 HTTP 请求
     * @param response 当前 HTTP 响应
     * @param filterChain 过滤器链
     */
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val token = extractBearerToken(request.getHeader(HttpHeaders.AUTHORIZATION))
        if (token != null && sessionManager.verify(token)) {
            filterChain.doFilter(request, response)
            return
        }

        writeUnauthorized(request, response)
    }

    /**
     * 向客户端写入统一的 401 JSON 响应。
     *
     * @param request 当前 HTTP 请求
     * @param response 当前 HTTP 响应
     */
    private fun writeUnauthorized(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val errorCode = AuthErrorCode.UNAUTHORIZED
        val locale = localeResolver.resolveLocale(request)
        val body = responseFactory.error(errorCode, locale)
        response.status = errorCode.httpStatus.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write(objectMapper.writeValueAsString(body))
    }

    companion object {
        private const val BEARER_PREFIX = "Bearer "
        private const val API_PREFIX = "/api/"
        private const val LOGIN_PATH = "/api/v1/auth/login"
        private const val TALON_PREFIX = "/api/v1/talon/"
        private const val OPENAPI_PATH = "/api/openapi.json"

        /**
         * 从 `Authorization` 请求头提取 Bearer 令牌。
         *
         * @param header 原始 `Authorization` 请求头值
         * @return 提取出的非空令牌，格式不合法时返回 `null`
         */
        fun extractBearerToken(header: String?): String? {
            if (header.isNullOrBlank() || !header.startsWith(BEARER_PREFIX, ignoreCase = true)) {
                return null
            }
            return header.substring(BEARER_PREFIX.length).trim().takeIf { it.isNotEmpty() }
        }
    }
}
