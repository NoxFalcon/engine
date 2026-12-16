package com.mewrix.noxfalcon.engine.pipeline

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
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

/**
 * 流水线模块错误码定义。
 *
 * @property httpStatus 对应的 HTTP 状态码
 * @property tag 国际化消息标签键
 */
enum class PipelineErrorCode(
    override val httpStatus: HttpStatus,
    override val tag: String,
) : ApiErrorCode {
    INVALID_PIPELINE_REQUEST(HttpStatus.BAD_REQUEST, "pipeline.invalid_request"),
    PIPELINE_NOT_FOUND(HttpStatus.NOT_FOUND, "pipeline.not_found"),
    ;

    override val code: String
        get() = name
}

/**
 * 创建或更新流水线的请求载荷。
 *
 * @property name 流水线名称
 * @property description 流水线描述
 * @property script Groovy 流水线脚本文本
 */
@Schema(description = "流水线保存请求体")
data class SavePipelineRequest(
    @field:Schema(description = "流水线名称", example = "deploy-service", requiredMode = Schema.RequiredMode.REQUIRED)
    val name: String = "",
    @field:Schema(description = "流水线描述", example = "Build and deploy service")
    val description: String = "",
    @field:Schema(description = "Groovy 流水线脚本文本", requiredMode = Schema.RequiredMode.REQUIRED)
    val script: String = "",
)

/**
 * 流水线详情响应载荷。
 *
 * @property id 流水线唯一标识
 * @property name 流水线名称
 * @property description 流水线描述
 * @property script Groovy 流水线脚本文本
 * @property createdAt 创建时间（Unix 秒）
 * @property updatedAt 最后更新时间（Unix 秒）
 */
@Schema(description = "流水线详情响应数据")
data class PipelineResponse(
    @field:Schema(description = "流水线唯一标识")
    val id: String,
    @field:Schema(description = "流水线名称")
    val name: String,
    @field:Schema(description = "流水线描述")
    val description: String,
    @field:Schema(description = "Groovy 流水线脚本文本")
    val script: String,
    @field:Schema(description = "创建时间（Unix 秒）", example = "1797427012")
    val createdAt: Long,
    @field:Schema(description = "最后更新时间（Unix 秒）", example = "1797427012")
    val updatedAt: Long,
)

/**
 * 流水线基础 CRUD REST 接口控制器（暂不执行脚本 DSL 校验）。
 */
@Tag(name = "Pipeline", description = "流水线管理接口")
@RestController
@RequestMapping("/api/v1/pipelines")
class PipelineController(
    private val pipelineMapper: PipelineMapper,
    private val responseFactory: ApiResponseFactory,
) {
    /**
     * 按最后更新时间倒序查询全部流水线列表。
     *
     * @return 流水线列表响应
     */
    @Operation(
        summary = "查询流水线列表",
        description = "需要管理员 Bearer 令牌鉴权；按最后更新时间倒序返回流水线列表。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @GetMapping
    fun listPipelines(): ApiResponse<List<PipelineResponse>> =
        responseFactory.ok(pipelineMapper.listAll().map { it.toResponse() })

    /**
     * 创建新的流水线记录。
     *
     * @param request 流水线保存请求体
     * @return 创建成功返回流水线详情（HTTP 201）
     */
    @Operation(
        summary = "创建流水线",
        description = "需要管理员 Bearer 令牌鉴权；校验基础非空字段后创建流水线（HTTP 201）。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @PostMapping
    fun createPipeline(
        @RequestBody request: SavePipelineRequest,
    ): ApiResponse<PipelineResponse> {
        val name = request.name.trim()
        val description = request.description.trim()
        if (name.isEmpty() || request.script.isBlank()) {
            return responseFactory.error(PipelineErrorCode.INVALID_PIPELINE_REQUEST)
        }

        val now = Instant.now().epochSecond
        val id = UUID.randomUUID().toString()
        pipelineMapper.insert(
            id = id,
            name = name,
            description = description,
            script = request.script,
            createdAt = now,
            updatedAt = now,
        )

        return responseFactory.created(
            PipelineResponse(
                id = id,
                name = name,
                description = description,
                script = request.script,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    /**
     * 按流水线 ID 查询单条流水线详情。
     *
     * @param id 流水线唯一标识
     * @return 流水线详情响应，不存在时返回 404
     */
    @Operation(
        summary = "查询流水线详情",
        description = "需要管理员 Bearer 令牌鉴权；按 ID 返回流水线完整信息。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @GetMapping("/{id}")
    fun getPipeline(
        @Parameter(description = "流水线唯一标识")
        @PathVariable id: String,
    ): ApiResponse<PipelineResponse> {
        val record =
            pipelineMapper.findById(id)
                ?: return responseFactory.error(PipelineErrorCode.PIPELINE_NOT_FOUND)
        return responseFactory.ok(record.toResponse())
    }

    /**
     * 按流水线 ID 更新名称、描述与脚本文本。
     *
     * @param id 流水线唯一标识
     * @param request 流水线保存请求体
     * @return 更新成功返回最新详情，不存在时返回 404
     */
    @Operation(
        summary = "更新流水线",
        description = "需要管理员 Bearer 令牌鉴权；更新指定流水线的名称、描述与脚本内容。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @PutMapping("/{id}")
    fun updatePipeline(
        @Parameter(description = "流水线唯一标识")
        @PathVariable id: String,
        @RequestBody request: SavePipelineRequest,
    ): ApiResponse<PipelineResponse> {
        val name = request.name.trim()
        val description = request.description.trim()
        if (name.isEmpty() || request.script.isBlank()) {
            return responseFactory.error(PipelineErrorCode.INVALID_PIPELINE_REQUEST)
        }

        val existing =
            pipelineMapper.findById(id)
                ?: return responseFactory.error(PipelineErrorCode.PIPELINE_NOT_FOUND)
        val now = Instant.now().epochSecond
        pipelineMapper.update(
            id = id,
            name = name,
            description = description,
            script = request.script,
            updatedAt = now,
        )

        return responseFactory.ok(
            PipelineResponse(
                id = id,
                name = name,
                description = description,
                script = request.script,
                createdAt = existing.createdAt,
                updatedAt = now,
            ),
        )
    }

    /**
     * 按流水线 ID 删除流水线记录。
     *
     * @param id 流水线唯一标识
     * @return 删除成功返回 `OK`，不存在时返回 404
     */
    @Operation(
        summary = "删除流水线",
        description = "需要管理员 Bearer 令牌鉴权；按 ID 删除流水线记录。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @DeleteMapping("/{id}")
    fun deletePipeline(
        @Parameter(description = "流水线唯一标识")
        @PathVariable id: String,
    ): ApiResponse<Unit> {
        if (pipelineMapper.deleteById(id) <= 0) {
            return responseFactory.error(PipelineErrorCode.PIPELINE_NOT_FOUND)
        }
        return responseFactory.ok()
    }

    private fun PipelineRecord.toResponse(): PipelineResponse =
        PipelineResponse(
            id = id,
            name = name,
            description = description,
            script = script,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
}
