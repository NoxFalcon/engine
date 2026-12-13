package com.mewrix.noxfalcon.engine.web

import org.springframework.http.HttpStatus

/**
 * 通用 HTTP 接口错误码枚举。
 *
 * @property httpStatus 对应的 HTTP 状态码
 * @property defaultMessage 默认英文错误描述
 */
enum class ApiErrorCode(
    val httpStatus: HttpStatus,
    val defaultMessage: String,
) {
    BAD_REQUEST(HttpStatus.BAD_REQUEST, "bad request"),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "unauthorized"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "forbidden"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "not found"),
    CONFLICT(HttpStatus.CONFLICT, "conflict"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "internal server error"),
}
