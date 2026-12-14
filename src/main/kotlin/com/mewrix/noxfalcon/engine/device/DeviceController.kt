package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.engine.web.ApiErrorCode
import com.mewrix.noxfalcon.engine.web.ApiResponse
import com.mewrix.noxfalcon.engine.web.ApiResponseFactory
import com.mewrix.noxfalcon.engine.web.OpenApiConfiguration
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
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
    DEVICE_NOT_FOUND(HttpStatus.NOT_FOUND, "device.not_found"),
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
    @field:Schema(description = "设备当前是否在线")
    val online: Boolean,
    @field:Schema(description = "操作系统名称", example = "linux", nullable = true)
    val os: String? = null,
    @field:Schema(description = "CPU 架构", example = "amd64", nullable = true)
    val arch: String? = null,
    @field:Schema(description = "talon 版本号", example = "0.1.0", nullable = true)
    val agentVersion: String? = null,
    @field:Schema(description = "最近一次心跳时间（Unix 秒级时间戳）", nullable = true)
    val lastSeenAt: Long? = null,
)

/**
 * 管理员设备详情响应载荷。
 *
 * @property id 设备唯一标识（规范化后的 Base64URL 无填充 Ed25519 公钥）
 * @property name 设备显示名称
 * @property online 设备当前是否在线
 * @property registeredAt 注册时间（Unix 秒）
 * @property os 操作系统名称（未上报时为 `null`）
 * @property arch CPU 架构（未上报时为 `null`）
 * @property agentVersion `talon` 版本号（未上报时为 `null`）
 * @property lastSeenAt 最近一次心跳时间（Unix 秒，未上报时为 `null`）
 */
@Schema(description = "已注册设备详情")
data class DeviceDetailResponse(
    @field:Schema(description = "设备唯一标识（规范化后的 Base64URL 无填充 Ed25519 公钥）")
    val id: String,
    @field:Schema(description = "设备显示名称")
    val name: String,
    @field:Schema(description = "设备当前是否在线")
    val online: Boolean,
    @field:Schema(description = "注册时间（Unix 秒级时间戳）", example = "1797166558")
    val registeredAt: Long,
    @field:Schema(description = "操作系统名称", example = "linux", nullable = true)
    val os: String?,
    @field:Schema(description = "CPU 架构", example = "amd64", nullable = true)
    val arch: String?,
    @field:Schema(description = "talon 版本号", example = "0.1.0", nullable = true)
    val agentVersion: String?,
    @field:Schema(description = "最近一次心跳时间（Unix 秒级时间戳）", nullable = true)
    val lastSeenAt: Long?,
)

/**
 * 重命名设备的请求载荷。
 *
 * @property name 新的设备显示名称
 */
@Schema(description = "重命名设备请求载荷")
data class RenameDeviceRequest(
    @field:Schema(description = "新的设备显示名称", example = "workstation-02")
    val name: String,
)

/**
 * 设备最近执行任务摘要响应载荷。
 *
 * @property taskId 任务唯一标识
 * @property action 动作类型（如 `shell`）
 * @property script 脚本内容
 * @property status 任务状态
 * @property exitCode 进程退出码（可选）
 * @property error 错误信息（可选）
 * @property createdAt 创建时间（Unix 秒）
 * @property finishedAt 完成时间（Unix 秒，可选）
 */
@Schema(description = "设备最近执行任务摘要")
data class DeviceTaskSummaryResponse(
    @field:Schema(description = "任务唯一标识")
    val taskId: String,
    @field:Schema(description = "动作类型", example = "shell")
    val action: String,
    @field:Schema(description = "执行的脚本文本")
    val script: String,
    @field:Schema(description = "任务状态", example = "SUCCEEDED")
    val status: String,
    @field:Schema(description = "进程退出码", nullable = true)
    val exitCode: Int?,
    @field:Schema(description = "错误信息", nullable = true)
    val error: String?,
    @field:Schema(description = "创建时间（Unix 秒级时间戳）")
    val createdAt: Long,
    @field:Schema(description = "完成时间（Unix 秒级时间戳）", nullable = true)
    val finishedAt: Long?,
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
    private val deviceHeartbeatMapper: DeviceHeartbeatMapper,
    private val deviceTaskMapper: DeviceTaskMapper,
    private val talonWebSocketHandler: TalonWebSocketHandler,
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
    fun listDevices(): ApiResponse<List<DeviceSummaryResponse>> {
        val heartbeatsByKey = deviceHeartbeatMapper.listAll().associateBy { it.publicKey }
        return responseFactory.ok(
            deviceRegistry.listAll().map {
                val heartbeat = heartbeatsByKey[it.publicKey]
                DeviceSummaryResponse(
                    id = it.publicKey,
                    name = it.name,
                    online = talonWebSocketHandler.isOnline(it.publicKey),
                    os = heartbeat?.os,
                    arch = heartbeat?.arch,
                    agentVersion = heartbeat?.agentVersion,
                    lastSeenAt = heartbeat?.lastSeenAt,
                )
            },
        )
    }

    /**
     * 按设备唯一标识（Ed25519 公钥）查询设备详情。
     *
     * @param id 设备唯一标识
     * @return 设备详情响应，不存在时返回 404
     */
    @Operation(
        summary = "查询设备详情",
        description = "需要管理员 Bearer 令牌鉴权；按设备唯一标识查询已注册设备详情。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @GetMapping("/{id}")
    fun getDevice(
        @Parameter(description = "设备唯一标识（Base64URL 无填充 Ed25519 公钥）")
        @PathVariable id: String,
    ): ApiResponse<DeviceDetailResponse> {
        val normalizedKey =
            deviceRegistry.normalizeEd25519PublicKey(id)
                ?: return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)
        val device =
            deviceRegistry.findByPublicKey(normalizedKey)
                ?: return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)

        val heartbeat = deviceHeartbeatMapper.findByPublicKey(device.publicKey)
        return responseFactory.ok(
            DeviceDetailResponse(
                id = device.publicKey,
                name = device.name,
                online = talonWebSocketHandler.isOnline(device.publicKey),
                registeredAt = device.registeredAt,
                os = heartbeat?.os,
                arch = heartbeat?.arch,
                agentVersion = heartbeat?.agentVersion,
                lastSeenAt = heartbeat?.lastSeenAt,
            ),
        )
    }

    /**
     * 按设备唯一标识查询该设备最近执行的任务记录。
     *
     * @param id 设备唯一标识
     * @param limit 返回条数上限（默认 20，最大 100）
     * @return 设备任务摘要列表，设备不存在时返回 404
     */
    @Operation(
        summary = "查询设备最近执行任务",
        description = "需要管理员 Bearer 令牌鉴权；按创建时间倒序返回指定设备最近执行的任务记录。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @GetMapping("/{id}/tasks")
    fun listDeviceTasks(
        @Parameter(description = "设备唯一标识（Base64URL 无填充 Ed25519 公钥）")
        @PathVariable id: String,
        @Parameter(description = "返回条数上限，默认 20，最大 100")
        @RequestParam(required = false) limit: Int?,
    ): ApiResponse<List<DeviceTaskSummaryResponse>> {
        val normalizedKey =
            deviceRegistry.normalizeEd25519PublicKey(id)
                ?: return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)
        deviceRegistry.findByPublicKey(normalizedKey)
            ?: return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)

        val effectiveLimit = (limit ?: DEFAULT_TASKS_LIMIT).coerceIn(1, MAX_TASKS_LIMIT)
        val tasks =
            deviceTaskMapper.listRecentByDevicePublicKey(normalizedKey, effectiveLimit).map {
                DeviceTaskSummaryResponse(
                    taskId = it.taskId,
                    action = it.action,
                    script = it.script,
                    status = it.status,
                    exitCode = it.exitCode,
                    error = it.error,
                    createdAt = it.createdAt,
                    finishedAt = it.finishedAt,
                )
            }
        return responseFactory.ok(tasks)
    }

    /**
     * 按设备唯一标识（Ed25519 公钥）更新设备显示名称。
     *
     * @param id 设备唯一标识
     * @param request 重命名请求体
     * @return 更新后的设备详情响应
     */
    @Operation(
        summary = "重命名设备",
        description = "需要管理员 Bearer 令牌鉴权；按设备唯一标识更新已注册设备的显示名称。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @PatchMapping("/{id}")
    fun renameDevice(
        @Parameter(description = "设备唯一标识（Base64URL 无填充 Ed25519 公钥）")
        @PathVariable id: String,
        @RequestBody request: RenameDeviceRequest,
    ): ApiResponse<DeviceDetailResponse> {
        val trimmedName = request.name.trim()
        if (trimmedName.isEmpty() || trimmedName.length > MAX_DEVICE_NAME_LENGTH) {
            return responseFactory.error(DeviceErrorCode.INVALID_DEVICE_REQUEST)
        }
        val normalizedKey =
            deviceRegistry.normalizeEd25519PublicKey(id)
                ?: return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)
        val updated =
            deviceRegistry.renameByPublicKey(normalizedKey, trimmedName)
                ?: return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)

        val heartbeat = deviceHeartbeatMapper.findByPublicKey(updated.publicKey)
        return responseFactory.ok(
            DeviceDetailResponse(
                id = updated.publicKey,
                name = updated.name,
                online = talonWebSocketHandler.isOnline(updated.publicKey),
                registeredAt = updated.registeredAt,
                os = heartbeat?.os,
                arch = heartbeat?.arch,
                agentVersion = heartbeat?.agentVersion,
                lastSeenAt = heartbeat?.lastSeenAt,
            ),
        )
    }

    /**
     * 按设备唯一标识（Ed25519 公钥）移除已注册设备。
     *
     * @param id 设备唯一标识
     * @return 删除成功返回 `OK`，不存在时返回 404
     */
    @Operation(
        summary = "移除设备",
        description = "需要管理员 Bearer 令牌鉴权；按设备唯一标识移除已注册设备。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @DeleteMapping("/{id}")
    fun deleteDevice(
        @Parameter(description = "设备唯一标识（Base64URL 无填充 Ed25519 公钥）")
        @PathVariable id: String,
    ): ApiResponse<Unit> {
        val normalizedKey =
            deviceRegistry.normalizeEd25519PublicKey(id)
                ?: return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)
        if (!deviceRegistry.deleteByPublicKey(normalizedKey)) {
            return responseFactory.error(DeviceErrorCode.DEVICE_NOT_FOUND)
        }
        return responseFactory.ok()
    }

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

    companion object {
        private const val MAX_DEVICE_NAME_LENGTH = 128
        private const val DEFAULT_TASKS_LIMIT = 20
        private const val MAX_TASKS_LIMIT = 100
    }
}
