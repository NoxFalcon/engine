package com.mewrix.noxfalcon.engine.web

import com.fasterxml.jackson.annotation.JsonIgnore
import com.mewrix.noxfalcon.engine.i18n.I18n
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.core.MethodParameter
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice
import java.util.Locale

/**
 * 统一 HTTP 接口响应体结构。
 *
 * @param T 业务数据类型
 * @property code 语义化状态码（`"OK"` 表示成功，其余为大写下划线错误码）
 * @property message 提示信息
 * @property data 业务载荷，无数据时为 `null`
 * @property httpStatus 对应的 HTTP 状态码（仅用于服务端自动回写状态码，不序列化输出）
 */
@Schema(description = "统一 HTTP 接口响应体")
data class ApiResponse<out T>(
    @field:Schema(description = "语义化状态码（OK 表示成功，其余为错误码）", example = "OK")
    val code: String,
    @field:Schema(description = "本地化提示信息", example = "ok")
    val message: String,
    @field:Schema(description = "业务数据载荷，无数据时为 null")
    val data: T? = null,
    @field:JsonIgnore
    val httpStatus: HttpStatus = HttpStatus.OK,
) {
    companion object {
        const val SUCCESS_CODE = "OK"

        /**
         * 构建无载荷的成功响应。
         *
         * @param message 成功提示信息
         * @return 统一成功响应
         */
        fun ok(message: String = "ok"): ApiResponse<Unit> =
            ApiResponse(code = SUCCESS_CODE, message = message, data = null)

        /**
         * 构建携带数据载荷的成功响应。
         *
         * @param data 业务数据
         * @param message 成功提示信息
         * @return 统一成功响应
         */
        fun <T> ok(
            data: T,
            message: String = "ok",
        ): ApiResponse<T> = ApiResponse(code = SUCCESS_CODE, message = message, data = data)

        /**
         * 构建资源创建成功的响应（HTTP 201 Created）。
         *
         * @param data 已创建的资源数据
         * @param message 成功提示信息
         * @return 统一成功响应
         */
        fun <T> created(
            data: T,
            message: String = "ok",
        ): ApiResponse<T> =
            ApiResponse(
                code = SUCCESS_CODE,
                message = message,
                data = data,
                httpStatus = HttpStatus.CREATED,
            )

        /**
         * 基于错误码契约与本地化消息构建失败响应，并保留对应的 HTTP 状态码。
         *
         * @param errorCode 模块错误码
         * @param message 本地化错误描述
         * @return 统一失败响应
         */
        fun error(
            errorCode: ApiErrorCode,
            message: String,
        ): ApiResponse<Nothing> = error(errorCode.code, message, errorCode.httpStatus)

        /**
         * 构建失败响应。
         *
         * @param code 语义化错误码（非空且不能为 `OK`）
         * @param message 错误描述
         * @param httpStatus 对应的 HTTP 状态码
         * @return 统一失败响应
         */
        fun error(
            code: String,
            message: String,
            httpStatus: HttpStatus = HttpStatus.BAD_REQUEST,
        ): ApiResponse<Nothing> {
            require(code.isNotBlank() && code != SUCCESS_CODE) {
                "Error code must not be blank or $SUCCESS_CODE"
            }
            return ApiResponse(code = code, message = message, data = null, httpStatus = httpStatus)
        }
    }
}

/**
 * 统一响应体工厂，自动结合当前请求语言解析标准化消息并支持占位符参数。
 */
@Component
class ApiResponseFactory(
    private val i18n: I18n,
) {
    /**
     * 构建无载荷的成功响应，自动解析 `CommonErrorCode.OK` 对应文案。
     *
     * @return 统一成功响应
     */
    fun ok(): ApiResponse<Unit> = ApiResponse.ok(i18n.getMessage(CommonErrorCode.OK))

    /**
     * 构建携带数据载荷的成功响应，自动解析 `CommonErrorCode.OK` 对应文案。
     *
     * @param data 业务数据
     * @param args 消息占位符参数
     * @return 统一成功响应
     */
    fun <T> ok(
        data: T,
        vararg args: Any,
    ): ApiResponse<T> = ApiResponse.ok(data, i18n.getMessage(CommonErrorCode.OK, *args))

    /**
     * 构建资源创建成功的响应（HTTP 201 Created），自动解析 `CommonErrorCode.OK` 对应文案。
     *
     * @param data 已创建的资源数据
     * @param args 消息占位符参数
     * @return 统一成功响应
     */
    fun <T> created(
        data: T,
        vararg args: Any,
    ): ApiResponse<T> = ApiResponse.created(data, i18n.getMessage(CommonErrorCode.OK, *args))

    /**
     * 基于错误码构建失败响应，自动按请求语言解析提示消息并填充占位符参数。
     *
     * @param errorCode 模块错误码
     * @param args 消息占位符参数
     * @return 统一失败响应
     */
    fun error(
        errorCode: ApiErrorCode,
        vararg args: Any,
    ): ApiResponse<Nothing> = ApiResponse.error(errorCode, i18n.getMessage(errorCode, *args))

    /**
     * 基于错误码与指定区域构建失败响应（适用于尚未进入 DispatcherServlet 的过滤器层）。
     *
     * @param errorCode 模块错误码
     * @param locale 目标区域
     * @param args 消息占位符参数
     * @return 统一失败响应
     */
    fun error(
        errorCode: ApiErrorCode,
        locale: Locale,
        vararg args: Any,
    ): ApiResponse<Nothing> = ApiResponse.error(errorCode, i18n.getMessage(errorCode, locale, *args))
}

/**
 * 自动将控制器返回的 `ApiResponse.httpStatus` 同步到 HTTP 响应状态码，避免控制器包裹 `ResponseEntity`。
 */
@RestControllerAdvice
class ApiResponseStatusAdvice : ResponseBodyAdvice<ApiResponse<*>> {
    /**
     * 仅拦截返回类型为 `ApiResponse` 的控制器方法。
     *
     * @param returnType 控制器方法返回类型元数据
     * @param converterType 所选消息转换器类型
     * @return 返回类型为 `ApiResponse` 时返回 `true`
     */
    override fun supports(
        returnType: MethodParameter,
        converterType: Class<out HttpMessageConverter<*>>,
    ): Boolean = ApiResponse::class.java.isAssignableFrom(returnType.parameterType)

    /**
     * 在写出响应体前将 `ApiResponse.httpStatus` 写入 HTTP 响应状态码。
     *
     * @param body 响应体实例
     * @param returnType 控制器方法返回类型元数据
     * @param selectedContentType 协商后的响应内容类型
     * @param selectedConverterType 所选消息转换器类型
     * @param request 当前 HTTP 请求
     * @param response 当前 HTTP 响应
     * @return 原样透传响应体
     */
    override fun beforeBodyWrite(
        body: ApiResponse<*>?,
        returnType: MethodParameter,
        selectedContentType: MediaType,
        selectedConverterType: Class<out HttpMessageConverter<*>>,
        request: ServerHttpRequest,
        response: ServerHttpResponse,
    ): ApiResponse<*>? {
        body?.let { response.setStatusCode(it.httpStatus) }
        if (selectedContentType.isCompatibleWith(MediaType.APPLICATION_JSON) && selectedContentType.charset == null) {
            response.headers.contentType = MediaType(MediaType.APPLICATION_JSON, Charsets.UTF_8)
        }
        return body
    }
}
