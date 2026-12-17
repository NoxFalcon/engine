package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.i18n.I18n
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDefinition
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDslException
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineDslSymbol
import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineTrigger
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
    INVALID_PIPELINE_SCRIPT(HttpStatus.BAD_REQUEST, "pipeline.invalid_script"),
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
 * @property nameLocked 名称是否由脚本声明并锁定不可在表单修改
 * @property descriptionLocked 描述是否由脚本声明并锁定不可在表单修改
 * @property triggers 从脚本解析得到的触发方式列表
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
    @field:Schema(description = "名称是否由脚本接管并锁定")
    val nameLocked: Boolean = false,
    @field:Schema(description = "描述是否由脚本接管并锁定")
    val descriptionLocked: Boolean = false,
    @field:Schema(description = "从脚本解析得到的触发方式列表")
    val triggers: List<String> = emptyList(),
    @field:Schema(description = "创建时间（Unix 秒）", example = "1797427012")
    val createdAt: Long,
    @field:Schema(description = "最后更新时间（Unix 秒）", example = "1797427012")
    val updatedAt: Long,
)

/**
 * 流水线 DSL 语法补全项描述。
 *
 * @property label 补全关键字名称
 * @property kind 补全类别（`block` / `directive`）
 * @property scope 适用作用域（`top_level` / `pipeline` / `agent` / `triggers`）
 * @property detail 简明签名提示
 * @property documentation 本地化说明文本
 * @property insertText CodeMirror 片段插入模板
 */
@Schema(description = "流水线 DSL 语法补全项")
data class PipelineDslCompletion(
    @field:Schema(description = "补全关键字名称", example = "pipeline")
    val label: String,
    @field:Schema(description = "补全类别", example = "block")
    val kind: String,
    @field:Schema(description = "适用作用域", example = "top_level")
    val scope: String,
    @field:Schema(description = "简明签名提示", example = "pipeline { ... }")
    val detail: String,
    @field:Schema(description = "本地化说明文本")
    val documentation: String,
    @field:Schema(description = "代码片段插入模板")
    val insertText: String,
)

/**
 * 流水线 CRUD 与 DSL 补全接口控制器，保存时执行白名单沙箱与 AST 结构校验。
 */
@Tag(name = "Pipeline", description = "流水线管理接口")
@RestController
@RequestMapping("/api/v1/pipelines")
class PipelineController(
    private val pipelineMapper: PipelineMapper,
    private val pipelineDsl: PipelineDsl,
    private val responseFactory: ApiResponseFactory,
    private val i18n: I18n,
) {
    /**
     * 查询当前已支持的流水线 DSL 语法补全元信息（用于前端编辑器自动补全）。
     *
     * @return DSL 语法补全项列表
     */
    @Operation(
        summary = "查询流水线 DSL 语法补全",
        description = "需要管理员 Bearer 令牌鉴权；返回当前后端已支持的 Groovy DSL 关键字与代码片段补全信息。",
        security = [SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)],
    )
    @GetMapping("/completions")
    fun listDslCompletions(): ApiResponse<List<PipelineDslCompletion>> =
        responseFactory.ok(
            PipelineDslSymbol.entries.map { symbol ->
                PipelineDslCompletion(
                    label = symbol.keyword,
                    kind = symbol.kind.id,
                    scope = symbol.scope.id,
                    detail = symbol.detail,
                    documentation = i18n.getMessage(symbol.docTag),
                    insertText = symbol.insertText,
                )
            },
        )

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
        val (resolved, errorResponse) = resolveSavePayload(request)
        if (errorResponse != null || resolved == null) {
            return errorResponse!!
        }

        val now = Instant.now().epochSecond
        val id = UUID.randomUUID().toString()
        pipelineMapper.insert(
            id = id,
            name = resolved.name,
            description = resolved.description,
            script = request.script,
            createdAt = now,
            updatedAt = now,
        )

        return responseFactory.created(
            PipelineResponse(
                id = id,
                name = resolved.name,
                description = resolved.description,
                script = request.script,
                nameLocked = resolved.nameLocked,
                descriptionLocked = resolved.descriptionLocked,
                triggers = resolved.triggers,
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
        val (resolved, errorResponse) = resolveSavePayload(request)
        if (errorResponse != null || resolved == null) {
            return errorResponse!!
        }

        val existing =
            pipelineMapper.findById(id)
                ?: return responseFactory.error(PipelineErrorCode.PIPELINE_NOT_FOUND)
        val now = Instant.now().epochSecond
        pipelineMapper.update(
            id = id,
            name = resolved.name,
            description = resolved.description,
            script = request.script,
            updatedAt = now,
        )

        return responseFactory.ok(
            PipelineResponse(
                id = id,
                name = resolved.name,
                description = resolved.description,
                script = request.script,
                nameLocked = resolved.nameLocked,
                descriptionLocked = resolved.descriptionLocked,
                triggers = resolved.triggers,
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

    /**
     * 校验脚本文本并解析保存载荷，若脚本声明了 `name` 或 `description` 则覆盖入参并标记锁定。
     *
     * @param request 流水线保存请求体
     * @return 解析结果与错误响应二元组
     */
    private fun resolveSavePayload(
        request: SavePipelineRequest,
    ): Pair<ResolvedSavePayload?, ApiResponse<PipelineResponse>?> {
        if (request.script.isBlank()) {
            return null to responseFactory.error(PipelineErrorCode.INVALID_PIPELINE_REQUEST)
        }
        val definition: PipelineDefinition =
            try {
                pipelineDsl.validateForSave(request.script)
            } catch (ex: GroovyCompileException) {
                return null to
                    responseFactory.error(
                        PipelineErrorCode.INVALID_PIPELINE_SCRIPT,
                        ex.message ?: "compile failed",
                    )
            } catch (ex: PipelineDslException) {
                val detail =
                    if (ex.messageTag != null) {
                        i18n.getMessage(ex.messageTag, *ex.messageArgs.toTypedArray())
                    } else {
                        ex.message ?: "invalid dsl"
                    }
                return null to responseFactory.error(PipelineErrorCode.INVALID_PIPELINE_SCRIPT, detail)
            }

        val effectiveName = definition.name ?: request.name.trim()
        if (effectiveName.isEmpty()) {
            return null to responseFactory.error(PipelineErrorCode.INVALID_PIPELINE_REQUEST)
        }
        val effectiveDescription = definition.description ?: request.description.trim()
        return ResolvedSavePayload(
            name = effectiveName,
            description = effectiveDescription,
            nameLocked = definition.name != null,
            descriptionLocked = definition.description != null,
            triggers = definition.triggers.map { it.toTriggerId() },
        ) to null
    }

    private fun PipelineRecord.toResponse(): PipelineResponse {
        val definition = runCatching { pipelineDsl.validateForSave(script) }.getOrNull()
        return PipelineResponse(
            id = id,
            name = name,
            description = description,
            script = script,
            nameLocked = definition?.name != null,
            descriptionLocked = definition?.description != null,
            triggers = definition?.triggers?.map { it.toTriggerId() }.orEmpty(),
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    private fun PipelineTrigger.toTriggerId(): String =
        when (this) {
            PipelineTrigger.Manual -> "MANUAL"
        }

    private data class ResolvedSavePayload(
        val name: String,
        val description: String,
        val nameLocked: Boolean,
        val descriptionLocked: Boolean,
        val triggers: List<String>,
    )
}
