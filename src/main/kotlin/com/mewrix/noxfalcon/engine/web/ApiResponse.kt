package com.mewrix.noxfalcon.engine.web

import com.mewrix.noxfalcon.engine.i18n.I18n
import org.springframework.stereotype.Component

/**
 * 统一 HTTP 接口响应体结构。
 *
 * @param T 业务数据类型
 * @property code 语义化状态码（`"OK"` 表示成功，其余为大写下划线错误码）
 * @property message 提示信息
 * @property data 业务载荷，无数据时为 `null`
 */
data class ApiResponse<T>(
    val code: String,
    val message: String,
    val data: T? = null,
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
         * 基于错误码契约与本地化消息构建失败响应。
         *
         * @param errorCode 模块错误码
         * @param message 本地化错误描述
         * @return 统一失败响应
         */
        fun error(
            errorCode: ApiErrorCode,
            message: String,
        ): ApiResponse<Unit> = error(errorCode.code, message)

        /**
         * 构建失败响应。
         *
         * @param code 语义化错误码（非空且不能为 `OK`）
         * @param message 错误描述
         * @return 统一失败响应
         */
        fun error(
            code: String,
            message: String,
        ): ApiResponse<Unit> {
            require(code.isNotBlank() && code != SUCCESS_CODE) {
                "Error code must not be blank or $SUCCESS_CODE"
            }
            return ApiResponse(code = code, message = message, data = null)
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
     * 基于错误码构建失败响应，自动按请求语言解析提示消息并填充占位符参数。
     *
     * @param errorCode 模块错误码
     * @param args 消息占位符参数
     * @return 统一失败响应
     */
    fun error(
        errorCode: ApiErrorCode,
        vararg args: Any,
    ): ApiResponse<Unit> = ApiResponse.error(errorCode, i18n.getMessage(errorCode, *args))
}
