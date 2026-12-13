package com.mewrix.noxfalcon.engine.web

import org.springframework.http.HttpStatus

/**
 * 接口状态码契约，各业务模块通过实现该接口声明各自状态码与国际化标签。
 */
interface ApiErrorCode {
    /** 语义化状态码（如 `OK`、`UNAUTHORIZED`）。 */
    val code: String

    /** 对应的 HTTP 状态码。 */
    val httpStatus: HttpStatus

    /** 国际化消息标签键（如 `common.ok`、`auth.unauthorized`）。 */
    val tag: String
}

/**
 * 通用 HTTP 接口状态码枚举。
 *
 * @property httpStatus 对应的 HTTP 状态码
 * @property tag 国际化消息标签键
 */
enum class CommonErrorCode(
    override val httpStatus: HttpStatus,
    override val tag: String,
) : ApiErrorCode {
    OK(HttpStatus.OK, "common.ok"),
    BAD_REQUEST(HttpStatus.BAD_REQUEST, "error.bad_request"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "error.forbidden"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "error.not_found"),
    CONFLICT(HttpStatus.CONFLICT, "error.conflict"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "error.internal_error"),
    ;

    override val code: String
        get() = name
}
