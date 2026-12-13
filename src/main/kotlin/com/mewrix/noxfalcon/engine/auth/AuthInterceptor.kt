package com.mewrix.noxfalcon.engine.auth

import com.mewrix.noxfalcon.engine.AppContext
import com.mewrix.noxfalcon.engine.session.SessionManager
import com.mewrix.noxfalcon.engine.web.ApiResponse
import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import tools.jackson.databind.ObjectMapper

/**
 * 基于 `Authorization: Bearer <token>` 请求头的接口鉴权拦截器。
 */
@Component
class AuthInterceptor(
    private val sessionManager: SessionManager,
    private val objectMapper: ObjectMapper,
    private val responseFactory: ApiResponseFactory,
) : HandlerInterceptor {
    /**
     * 校验请求携带的 Bearer 令牌，未认证请求直接返回 401。
     *
     * @param request 当前 HTTP 请求
     * @param response 当前 HTTP 响应
     * @param handler 目标处理器
     * @return 校验通过返回 `true`，否则写入 401 响应并返回 `false`
     */
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        // 放行 CORS 预检请求，避免浏览器跨域握手被拦截
        if (HttpMethod.OPTIONS.matches(request.method)) {
            return true
        }

        val token = extractBearerToken(request.getHeader(HttpHeaders.AUTHORIZATION))
        if (token != null && sessionManager.verify(token)) {
            return true
        }

        writeUnauthorized(response)
        return false
    }

    /**
     * 向客户端写入统一的 401 JSON 响应。
     *
     * @param response 当前 HTTP 响应
     */
    private fun writeUnauthorized(response: HttpServletResponse) {
        val errorCode = AuthErrorCode.UNAUTHORIZED
        val body = responseFactory.error(errorCode)
        response.status = errorCode.httpStatus.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write(objectMapper.writeValueAsString(body))
    }

    companion object {
        private const val BEARER_PREFIX = "Bearer "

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

/**
 * WebMVC 拦截器注册配置，保护 `/api/` 下接口并放行公开端点。
 */
@Configuration
class AuthWebMvcConfiguration(
    private val authInterceptor: AuthInterceptor,
    private val appContext: AppContext,
) : WebMvcConfigurer {
    /**
     * 注册鉴权拦截器并配置公开路径白名单。
     *
     * @param registry Spring MVC 拦截器注册表
     */
    override fun addInterceptors(registry: InterceptorRegistry) {
        val registration =
            registry
                .addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                    "/api/v1/auth/login",
                    "/api/v1/devices/register",
                )

        // 非生产环境放行 OpenAPI 文档端点，生产环境必须携带令牌访问
        if (!appContext.isProd()) {
            registration.excludePathPatterns("/api/openapi.json")
        }
    }
}
