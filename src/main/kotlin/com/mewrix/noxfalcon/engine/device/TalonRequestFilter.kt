package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.web.ApiErrorCode
import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.LocaleResolver
import tools.jackson.databind.ObjectMapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader

/**
 * `talon` 设备请求过滤器，统一在过滤器层完成时间戳校验、请求体缓存与 Ed25519 签名校验。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class TalonRequestFilter(
    private val talonRequestVerifier: TalonRequestVerifier,
    private val objectMapper: ObjectMapper,
    private val responseFactory: ApiResponseFactory,
    private val localeResolver: LocaleResolver,
) : OncePerRequestFilter() {
    /**
     * 仅拦截 `talon` 设备接口路径，跳过预检请求与管理员签发接口 `/api/v1/devices/tokens`。
     *
     * @param request 当前 HTTP 请求
     * @return 不需要校验返回 `true`
     */
    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        if (HttpMethod.OPTIONS.matches(request.method)) {
            return true
        }
        val uri = request.requestURI
        return !uri.startsWith(DEVICES_PREFIX) || uri == TOKENS_PATH
    }

    /**
     * 校验 `X-Talon-Timestamp`；注册后接口额外缓存请求体并校验 Ed25519 签名，通过后将可重复读请求透传下游。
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
        val timestamp = request.getHeader(TalonRequestVerifier.TIMESTAMP_HEADER)
        if (!talonRequestVerifier.verifyTimestamp(timestamp)) {
            writeError(request, response, DeviceErrorCode.INVALID_TIMESTAMP)
            return
        }

        // 注册端点处于设备入网阶段，尚未持有已注册身份，仅校验时间戳
        if (request.requestURI == REGISTER_PATH) {
            filterChain.doFilter(request, response)
            return
        }

        // 先按声明长度快速拒绝超限请求，再执行有界读取，避免恶意大包触发 OOM
        if (request.contentLengthLong > MAX_CACHED_BODY_BYTES) {
            writeError(request, response, DeviceErrorCode.PAYLOAD_TOO_LARGE)
            return
        }

        val cachedBody =
            try {
                readBoundedBody(request)
            } catch (_: BodyTooLargeException) {
                writeError(request, response, DeviceErrorCode.PAYLOAD_TOO_LARGE)
                return
            }

        val cachedRequest = CachedBodyHttpServletRequest(request, cachedBody)
        val publicKey = cachedRequest.getHeader(TalonRequestVerifier.PUBLIC_KEY_HEADER)
        val signature = cachedRequest.getHeader(TalonRequestVerifier.SIGNATURE_HEADER)

        if (!talonRequestVerifier.verifySignature(
                rawPublicKey = publicKey,
                method = cachedRequest.method,
                path = cachedRequest.requestURI,
                rawTimestamp = timestamp,
                bodyBytes = cachedRequest.cachedBody,
                rawSignature = signature,
            )
        ) {
            writeError(request, response, DeviceErrorCode.INVALID_SIGNATURE)
            return
        }

        filterChain.doFilter(cachedRequest, response)
    }

    /**
     * 向客户端写入统一的错误 JSON 响应。
     *
     * @param request 当前 HTTP 请求
     * @param response 当前 HTTP 响应
     * @param errorCode 设备模块错误码
     */
    private fun writeError(
        request: HttpServletRequest,
        response: HttpServletResponse,
        errorCode: ApiErrorCode,
    ) {
        val locale = localeResolver.resolveLocale(request)
        val body = responseFactory.error(errorCode, locale)
        response.status = errorCode.httpStatus.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write(objectMapper.writeValueAsString(body))
    }

    /**
     * 读取并缓存不超过上限的请求体，无请求体方法直接返回空字节数组。
     *
     * @param request 当前 HTTP 请求
     * @return 请求体字节数组
     */
    private fun readBoundedBody(request: HttpServletRequest): ByteArray {
        if (HttpMethod.GET.matches(request.method) ||
            HttpMethod.HEAD.matches(request.method) ||
            request.contentLengthLong == 0L
        ) {
            return ByteArray(0)
        }
        return readBoundedBytes(request.inputStream, MAX_CACHED_BODY_BYTES)
    }

    companion object {
        private const val DEVICES_PREFIX = "/api/v1/devices/"
        private const val REGISTER_PATH = "/api/v1/devices/register"
        private const val TOKENS_PATH = "/api/v1/devices/tokens"
        const val MAX_CACHED_BODY_BYTES = 1024 * 1024

        /**
         * 有界读取输入流，超过 [maxBytes] 时立即抛出 [BodyTooLargeException]。
         *
         * @param input 请求体输入流
         * @param maxBytes 允许的最大字节数
         * @return 读取到的完整字节数组
         */
        fun readBoundedBytes(
            input: InputStream,
            maxBytes: Int = MAX_CACHED_BODY_BYTES,
        ): ByteArray {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            val output = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read == -1) {
                    break
                }
                total += read
                if (total > maxBytes) {
                    throw BodyTooLargeException()
                }
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }
    }
}

/**
 * 请求体超过有界缓存上限时抛出的内部信号异常。
 */
private class BodyTooLargeException : RuntimeException()

/**
 * 内存缓存请求体的 [HttpServletRequestWrapper]，支持过滤器验签后控制器继续读取 `@RequestBody`。
 */
private class CachedBodyHttpServletRequest(
    request: HttpServletRequest,
    val cachedBody: ByteArray,
) : HttpServletRequestWrapper(request) {
    override fun getInputStream(): ServletInputStream {
        val stream = ByteArrayInputStream(cachedBody)
        return object : ServletInputStream() {
            override fun isFinished(): Boolean = stream.available() == 0

            override fun isReady(): Boolean = true

            override fun setReadListener(listener: ReadListener?) = Unit

            override fun read(): Int = stream.read()
        }
    }

    override fun getReader(): BufferedReader =
        BufferedReader(InputStreamReader(inputStream, characterEncoding ?: Charsets.UTF_8.name()))
}
