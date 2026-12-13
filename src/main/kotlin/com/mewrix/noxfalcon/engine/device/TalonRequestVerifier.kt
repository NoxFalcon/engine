package com.mewrix.noxfalcon.engine.device

import org.springframework.stereotype.Component
import java.time.Instant
import kotlin.math.abs

/**
 * `talon` 设备请求校验器，统一校验请求头时间戳（后续注册后接口将在此扩展 Ed25519 签名校验）。
 */
@Component
class TalonRequestVerifier {
    /**
     * 校验请求头中的 Unix 秒级时间戳是否在允许的时间窗口内。
     *
     * @param rawTimestamp `X-Talon-Timestamp` 请求头原始字符串
     * @param now 当前服务端时间（Unix 秒）
     * @return 时间戳格式合法且未超出允许偏移窗口时返回 `true`
     */
    fun verifyTimestamp(
        rawTimestamp: String?,
        now: Long = Instant.now().epochSecond,
    ): Boolean {
        val timestamp = rawTimestamp?.trim()?.toLongOrNull() ?: return false
        return abs(now - timestamp) <= MAX_SKEW_SECONDS
    }

    companion object {
        const val TIMESTAMP_HEADER = "X-Talon-Timestamp"
        const val MAX_SKEW_SECONDS = 300L
    }
}
