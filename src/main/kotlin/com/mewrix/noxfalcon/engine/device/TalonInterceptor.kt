package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import tools.jackson.databind.ObjectMapper

/**
 * `talon` 设备请求拦截器，统一校验请求头 `X-Talon-Timestamp` 与允许的时间偏差阈值。
 */
@Component
class TalonInterceptor(
    private val talonRequestVerifier: TalonRequestVerifier,
    private val objectMapper: ObjectMapper,
    private val responseFactory: ApiResponseFactory,
) : HandlerInterceptor {
    /**
     * 校验 `talon` 请求时间戳是否在允许阈值内，非法或超时直接返回 401。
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
        if (HttpMethod.OPTIONS.matches(request.method)) {
            return true
        }

        val timestamp = request.getHeader(TalonRequestVerifier.TIMESTAMP_HEADER)
        if (talonRequestVerifier.verifyTimestamp(timestamp)) {
            return true
        }

        writeInvalidTimestamp(response)
        return false
    }

    /**
     * 向客户端写入统一的时间戳校验失败 JSON 响应。
     *
     * @param response 当前 HTTP 响应
     */
    private fun writeInvalidTimestamp(response: HttpServletResponse) {
        val errorCode = DeviceErrorCode.INVALID_TIMESTAMP
        val body = responseFactory.error(errorCode)
        response.status = errorCode.httpStatus.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write(objectMapper.writeValueAsString(body))
    }
}

/**
 * `talon` 设备接口拦截器注册配置，对所有 `talon` 端点启用统一请求校验。
 */
@Configuration
class TalonWebMvcConfiguration(
    private val talonInterceptor: TalonInterceptor,
) : WebMvcConfigurer {
    /**
     * 注册 `talon` 请求拦截器，拦截 `/api/v1/devices` 下接口并排除管理员签发接口 `/api/v1/devices/tokens`。
     *
     * @param registry Spring MVC 拦截器注册表
     */
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry
            .addInterceptor(talonInterceptor)
            .addPathPatterns("/api/v1/devices/**")
            .excludePathPatterns("/api/v1/devices/tokens")
    }
}
