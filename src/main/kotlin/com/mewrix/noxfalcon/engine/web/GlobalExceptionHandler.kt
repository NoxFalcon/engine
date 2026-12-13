package com.mewrix.noxfalcon.engine.web

import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * 全局异常兜底处理器，统一收口异常为 `ApiResponse` 且不向外暴露内部异常明细。
 */
@RestControllerAdvice
class GlobalExceptionHandler(
    private val responseFactory: ApiResponseFactory,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 处理请求体解析失败、参数类型不匹配等客户端请求错误。
     *
     * @param ex 捕获的请求异常
     * @return 统一的 `BAD_REQUEST` 响应
     */
    @ExceptionHandler(
        HttpMessageNotReadableException::class,
        MethodArgumentTypeMismatchException::class,
        MissingServletRequestParameterException::class,
        MissingRequestHeaderException::class,
        HttpRequestMethodNotSupportedException::class,
    )
    fun handleBadRequest(ex: Exception): ApiResponse<Nothing> {
        log.debug("Invalid client request: {}", ex.javaClass.simpleName)
        return responseFactory.error(CommonErrorCode.BAD_REQUEST)
    }

    /**
     * 处理未匹配到路由或静态资源的请求。
     *
     * @return 统一的 `NOT_FOUND` 响应
     */
    @ExceptionHandler(
        NoHandlerFoundException::class,
        NoResourceFoundException::class,
    )
    fun handleNotFound(): ApiResponse<Nothing> = responseFactory.error(CommonErrorCode.NOT_FOUND)

    /**
     * 兜底处理未预期异常，仅记录服务端日志，不向客户端透出异常堆栈或明细。
     *
     * @param request 当前 HTTP 请求
     * @param ex 未捕获异常
     * @return 统一的 `INTERNAL_ERROR` 响应
     */
    @ExceptionHandler(Exception::class)
    fun handleUnexpected(
        request: HttpServletRequest,
        ex: Exception,
    ): ApiResponse<Nothing> {
        log.error("Unhandled exception for {} {}", request.method, request.requestURI, ex)
        return responseFactory.error(CommonErrorCode.INTERNAL_ERROR)
    }
}
