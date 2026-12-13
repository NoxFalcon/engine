package com.mewrix.noxfalcon.engine.web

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
         * 基于通用错误码枚举构建失败响应。
         *
         * @param errorCode 通用错误码枚举
         * @param message 错误描述，默认使用枚举预设文案
         * @return 统一失败响应
         */
        fun error(
            errorCode: ApiErrorCode,
            message: String = errorCode.defaultMessage,
        ): ApiResponse<Unit> = error(errorCode.name, message)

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
