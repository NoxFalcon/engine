package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.web.ApiResponse
import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import com.mewrix.noxfalcon.engine.web.OpenApiConfiguration
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 签发一次性设备注册码的响应载荷。
 *
 * @property token 一次性设备注册码
 * @property expiresAt 过期时间（Unix 秒）
 */
@Schema(description = "一次性设备注册码响应数据")
data class EnrollmentTokenResponse(
    @field:Schema(description = "一次性设备注册码（仅签发时返回一次）")
    val token: String,
    @field:Schema(description = "注册码过期时间（Unix 秒级时间戳）", example = "1797166558")
    val expiresAt: Long,
)

/**
 * 设备接入与管理 REST 接口控制器。
 */
@Tag(name = "Device", description = "设备注册与管理接口")
@RestController
@RequestMapping("/api/v1/devices")
class DeviceController(
    private val enrollmentTokenManager: EnrollmentTokenManager,
    private val responseFactory: ApiResponseFactory,
) {
    /**
     * 为管理员签发一个一次性设备注册码，供 `talon` 在有效期内注册接入。
     *
     * @return 包含一次性注册码与过期时间的创建响应（HTTP 201）
     */
    @Operation(
        summary = "签发一次性设备注册码",
        description = "需要管理员 Bearer 令牌鉴权；生成短期有效的一次性注册码，供 talon 兑换设备凭证。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @PostMapping("/tokens")
    fun createEnrollmentToken(): ApiResponse<EnrollmentTokenResponse> {
        val issued = enrollmentTokenManager.issue()
        return responseFactory.created(
            EnrollmentTokenResponse(
                token = issued.token,
                expiresAt = issued.expiresAt,
            ),
        )
    }
}
