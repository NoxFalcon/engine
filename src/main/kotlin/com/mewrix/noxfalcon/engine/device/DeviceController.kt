package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.web.ApiErrorCode
import com.mewrix.noxfalcon.engine.web.ApiResponse
import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import com.mewrix.noxfalcon.engine.web.OpenApiConfiguration
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 设备模块错误码定义。
 *
 * @property httpStatus 对应的 HTTP 状态码
 * @property tag 国际化消息标签键
 */
enum class DeviceErrorCode(
    override val httpStatus: HttpStatus,
    override val tag: String,
) : ApiErrorCode {
    INVALID_DEVICE_REQUEST(HttpStatus.BAD_REQUEST, "device.invalid_request"),
    INVALID_TIMESTAMP(HttpStatus.UNAUTHORIZED, "device.invalid_timestamp"),
    INVALID_SIGNATURE(HttpStatus.UNAUTHORIZED, "device.invalid_signature"),
    PAYLOAD_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "device.payload_too_large"),
    INVALID_ENROLLMENT_TOKEN(HttpStatus.UNAUTHORIZED, "device.invalid_enrollment_token"),
    DEVICE_ALREADY_EXISTS(HttpStatus.CONFLICT, "device.already_exists"),
    ;

    override val code: String
        get() = name
}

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
 * `talon` 设备注册请求载荷。
 *
 * @property enrollmentToken Console 签发的一次性注册码
 * @property name 设备名称
 * @property publicKey Base64URL（无填充）编码的 Ed25519 公钥（设备唯一标识与请求验签）
 * @property encPublicKey Base64URL（无填充）编码的 X25519 公钥（用于服务端向设备单向加密）
 */
@Schema(description = "设备注册请求体")
data class RegisterDeviceRequest(
    @field:Schema(description = "一次性设备注册码", requiredMode = Schema.RequiredMode.REQUIRED)
    val enrollmentToken: String = "",
    @field:Schema(description = "设备显示名称", example = "workstation-01", requiredMode = Schema.RequiredMode.REQUIRED)
    val name: String = "",
    @field:Schema(
        description = "Base64URL（无填充）编码的 Ed25519 公钥（作为设备唯一标识与签名验签）",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val publicKey: String = "",
    @field:Schema(
        description = "Base64URL（无填充）编码的 X25519 公钥（用于服务端向设备单向加密）",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val encPublicKey: String = "",
)

/**
 * 设备注册成功响应载荷。
 *
 * @property publicKey 规范化后的 Ed25519 公钥（设备唯一标识）
 * @property encPublicKey 规范化后的 X25519 公钥
 * @property name 设备名称
 * @property registeredAt 注册时间（Unix 秒）
 */
@Schema(description = "设备注册成功响应数据")
data class RegisterDeviceResponse(
    @field:Schema(description = "规范化后的 Base64URL（无填充）Ed25519 公钥（设备唯一标识）")
    val publicKey: String,
    @field:Schema(description = "规范化后的 Base64URL（无填充）X25519 公钥")
    val encPublicKey: String,
    @field:Schema(description = "设备显示名称")
    val name: String,
    @field:Schema(description = "注册时间（Unix 秒级时间戳）", example = "1797166558")
    val registeredAt: Long,
)

/**
 * 管理员设备列表项响应载荷（仅保留前端展示与定位所需的最小字段）。
 *
 * @property id 设备唯一标识（规范化后的 Base64URL 无填充 Ed25519 公钥）
 * @property name 设备名称
 */
@Schema(description = "已注册设备列表项")
data class DeviceSummaryResponse(
    @field:Schema(description = "设备唯一标识（规范化后的 Base64URL 无填充 Ed25519 公钥）")
    val id: String,
    @field:Schema(description = "设备显示名称")
    val name: String,
)

/**
 * 设备接入与管理 REST 接口控制器。
 */
@Tag(name = "Device", description = "设备注册与管理接口")
@RestController
@RequestMapping("/api/v1/devices")
class DeviceController(
    private val enrollmentTokenManager: EnrollmentTokenManager,
    private val deviceRegistry: DeviceRegistry,
    private val responseFactory: ApiResponseFactory,
) {
    /**
     * 查询全部已注册设备列表（按注册时间倒序）。
     *
     * @return 已注册设备列表响应
     */
    @Operation(
        summary = "查询已注册设备列表",
        description = "需要管理员 Bearer 令牌鉴权；按注册时间倒序返回全部已注册设备。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @GetMapping
    fun listDevices(): ApiResponse<List<DeviceSummaryResponse>> =
        responseFactory.ok(
            deviceRegistry.listAll().map {
                DeviceSummaryResponse(
                    id = it.publicKey,
                    name = it.name,
                )
            },
        )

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

    /**
     * `talon` 凭一次性注册码、Ed25519 公钥（同时作为设备唯一标识）与 X25519 加密公钥完成注册。
     *
     * @param request 设备注册请求体
     * @return 注册成功返回设备信息（HTTP 201），失败返回对应错误响应
     */
    @Operation(
        summary = "设备注册接入",
        description = "公开端点；talon 需在请求头携带 X-Talon-Timestamp（Unix 秒），并提交一次性注册码、Ed25519 公钥与 X25519 加密公钥完成注册。",
        parameters = [
            Parameter(
                name = TalonRequestVerifier.TIMESTAMP_HEADER,
                `in` = ParameterIn.HEADER,
                description = "talon 请求时间戳（Unix 秒级时间戳）",
                required = true,
                example = "1797166558",
            ),
        ],
    )
    @PostMapping("/register")
    fun registerDevice(
        @RequestBody request: RegisterDeviceRequest,
    ): ApiResponse<RegisterDeviceResponse> {
        val deviceName = request.name.trim()
        val normalizedKey = deviceRegistry.normalizeEd25519PublicKey(request.publicKey)
        val normalizedEncKey = deviceRegistry.normalizeX25519PublicKey(request.encPublicKey)
        if (request.enrollmentToken.isBlank() || deviceName.isEmpty() || normalizedKey == null ||
            normalizedEncKey == null
        ) {
            return responseFactory.error(DeviceErrorCode.INVALID_DEVICE_REQUEST)
        }

        // 先检查公钥冲突，避免因重复注册白白消耗一次性注册码
        if (deviceRegistry.findByPublicKey(normalizedKey) != null) {
            return responseFactory.error(DeviceErrorCode.DEVICE_ALREADY_EXISTS)
        }

        if (!enrollmentTokenManager.consume(request.enrollmentToken)) {
            return responseFactory.error(DeviceErrorCode.INVALID_ENROLLMENT_TOKEN)
        }

        val registered =
            deviceRegistry.registerIfAbsent(
                normalizedPublicKey = normalizedKey,
                normalizedEncPublicKey = normalizedEncKey,
                name = deviceName,
            ) ?: return responseFactory.error(DeviceErrorCode.DEVICE_ALREADY_EXISTS)

        return responseFactory.created(
            RegisterDeviceResponse(
                publicKey = registered.publicKey,
                encPublicKey = registered.encPublicKey,
                name = registered.name,
                registeredAt = registered.registeredAt,
            ),
        )
    }
}
