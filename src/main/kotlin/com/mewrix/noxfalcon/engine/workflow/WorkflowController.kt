package com.mewrix.noxfalcon.engine.workflow

import com.mewrix.noxfalcon.engine.device.DeviceTaskDispatcher
import com.mewrix.noxfalcon.engine.i18n.I18n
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
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

/**
 * 工作流模块错误码定义。
 *
 * @property httpStatus 对应的 HTTP 状态码
 * @property tag 国际化消息标签键
 */
enum class WorkflowErrorCode(
    override val httpStatus: HttpStatus,
    override val tag: String,
) : ApiErrorCode {
    INVALID_WORKFLOW_REQUEST(HttpStatus.BAD_REQUEST, "workflow.invalid_request"),
    WORKFLOW_CYCLE_DETECTED(HttpStatus.BAD_REQUEST, "workflow.cycle_detected"),
    WORKFLOW_NOT_FOUND(HttpStatus.NOT_FOUND, "workflow.not_found"),
    WORKFLOW_RUN_NOT_FOUND(HttpStatus.NOT_FOUND, "workflow.run_not_found"),
    ;

    override val code: String
        get() = name
}

/**
 * 画布节点坐标。
 *
 * @property x 横坐标
 * @property y 纵坐标
 */
@Schema(description = "画布节点坐标")
data class NodePosition(
    @field:Schema(description = "X 坐标", example = "120.0")
    val x: Double = 0.0,
    @field:Schema(description = "Y 坐标", example = "80.0")
    val y: Double = 0.0,
)

/**
 * 工作流画布节点定义（参考 n8n 节点模型，支持版本控制与临时禁用）。
 *
 * @property id 节点唯一标识（画布内唯一）
 * @property type 节点类型（如 `trigger.manual`、`device.shell`）
 * @property typeVersion 节点配置版本（默认 `1`）
 * @property label 节点显示名称
 * @property disabled 是否在执行时跳过该节点（默认 `false`）
 * @property position 画布坐标
 * @property config 节点配置载荷
 */
@Schema(description = "工作流画布节点")
data class WorkflowNode(
    @field:Schema(description = "节点唯一标识", example = "node-1", requiredMode = Schema.RequiredMode.REQUIRED)
    val id: String = "",
    @field:Schema(description = "节点类型", example = "device.shell", requiredMode = Schema.RequiredMode.REQUIRED)
    val type: String = "",
    @field:Schema(description = "节点配置版本号", example = "1", defaultValue = "1")
    val typeVersion: Int = 1,
    @field:Schema(description = "节点显示标题", example = "执行脚本")
    val label: String = "",
    @field:Schema(description = "是否禁用该节点（禁用后执行引擎跳过）", defaultValue = "false")
    val disabled: Boolean = false,
    @field:Schema(description = "画布位置")
    val position: NodePosition = NodePosition(),
    @field:Schema(description = "节点配置参数")
    val config: Map<String, Any?> = emptyMap(),
)

/**
 * 工作流画布有向边定义（支持多出口/多入口分支端口）。
 *
 * @property id 连线唯一标识
 * @property source 源节点 ID
 * @property target 目标节点 ID
 * @property sourceHandle 源节点输出端口标识（如条件分支 `"true"` / `"false"`，可选）
 * @property targetHandle 目标节点输入端口标识（可选）
 */
@Schema(description = "工作流节点连线")
data class WorkflowEdge(
    @field:Schema(description = "连线标识", example = "edge-1-2")
    val id: String = "",
    @field:Schema(description = "上游源节点 ID", example = "node-1", requiredMode = Schema.RequiredMode.REQUIRED)
    val source: String = "",
    @field:Schema(description = "下游目标节点 ID", example = "node-2", requiredMode = Schema.RequiredMode.REQUIRED)
    val target: String = "",
    @field:Schema(description = "源节点输出端口标识（用于多分支节点）", example = "default", nullable = true)
    val sourceHandle: String? = null,
    @field:Schema(description = "目标节点输入端口标识", example = "default", nullable = true)
    val targetHandle: String? = null,
)

/**
 * 创建或更新工作流请求载荷。
 *
 * @property name 工作流名称
 * @property description 工作流描述（可选）
 * @property nodes 节点列表
 * @property edges 有向边列表
 */
@Schema(description = "保存工作流请求体")
data class SaveWorkflowRequest(
    @field:Schema(description = "工作流名称", example = "多机健康检查", requiredMode = Schema.RequiredMode.REQUIRED)
    val name: String = "",
    @field:Schema(description = "工作流描述", nullable = true)
    val description: String? = null,
    @field:Schema(description = "画布节点列表")
    val nodes: List<WorkflowNode> = emptyList(),
    @field:Schema(description = "节点连线列表")
    val edges: List<WorkflowEdge> = emptyList(),
    @field:Schema(description = "是否启用该工作流（默认 true）", nullable = true)
    val active: Boolean? = null,
)

/**
 * 快捷切换工作流启用/停用状态请求载荷。
 *
 * @property active 目标启用状态
 */
@Schema(description = "切换工作流启用状态请求体")
data class SetWorkflowActiveRequest(
    @field:Schema(description = "是否启用", requiredMode = Schema.RequiredMode.REQUIRED)
    val active: Boolean,
)

/**
 * 触发工作流运行可选请求载荷。
 *
 * @property triggerNodeId 指定触发本次运行的触发器节点 ID（多触发器工作流可选）
 * @property runName 单次运行名称（可选，留空时默认生成 `#序号`）
 */
@Schema(description = "触发工作流运行请求体")
data class TriggerWorkflowRunRequest(
    @field:Schema(description = "指定触发器节点 ID（可选）", example = "node-1", nullable = true)
    val triggerNodeId: String? = null,
    @field:Schema(description = "单次运行名称（可选）", example = "发布构建 #12", nullable = true)
    val runName: String? = null,
)

/**
 * 工作流列表项响应载荷。
 *
 * @property id 工作流唯一标识
 * @property name 工作流名称
 * @property description 工作流描述
 * @property active 是否处于启用状态
 * @property nodeCount 画布节点总数
 * @property triggerTypes 触发器类型列表
 * @property lastRunStatus 最近一次运行状态（无运行记录时为 `null`）
 * @property lastRunAt 最近一次运行开始时间（Unix 秒，无运行记录时为 `null`）
 * @property recentRuns 最近 N 次运行摘要列表（按时间正序）
 * @property updatedAt 最近更新时间（Unix 秒）
 */
@Schema(description = "工作流列表项")
data class WorkflowSummaryResponse(
    @field:Schema(description = "工作流唯一标识")
    val id: String,
    @field:Schema(description = "工作流名称")
    val name: String,
    @field:Schema(description = "工作流描述", nullable = true)
    val description: String?,
    @field:Schema(description = "是否启用")
    val active: Boolean,
    @field:Schema(description = "节点数量")
    val nodeCount: Int,
    @field:Schema(description = "触发器类型列表")
    val triggerTypes: List<String>,
    @field:Schema(description = "最近运行状态", nullable = true)
    val lastRunStatus: String?,
    @field:Schema(description = "最近运行时间（Unix 秒级时间戳）", nullable = true)
    val lastRunAt: Long?,
    @field:Schema(description = "最近运行历史列表（按时间正序）")
    val recentRuns: List<WorkflowRecentRunItem> = emptyList(),
    @field:Schema(description = "最近更新时间（Unix 秒级时间戳）")
    val updatedAt: Long,
)

/**
 * 工作流近期单次运行轻量摘要，用于列表近期构建条形图展示。
 *
 * @property runId 运行实例唯一标识
 * @property runNumber 工作流内运行序号（可选）
 * @property runName 单次运行名称（可选）
 * @property status 运行状态
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 结束时间（Unix 秒，未结束时为 `null`）
 */
@Schema(description = "工作流近期运行摘要")
data class WorkflowRecentRunItem(
    @field:Schema(description = "运行实例唯一标识")
    val runId: String,
    @field:Schema(description = "工作流内运行序号", nullable = true)
    val runNumber: Int? = null,
    @field:Schema(description = "单次运行名称", nullable = true)
    val runName: String? = null,
    @field:Schema(description = "运行状态", example = "SUCCEEDED")
    val status: String,
    @field:Schema(description = "开始时间（Unix 秒级时间戳）")
    val startedAt: Long,
    @field:Schema(description = "结束时间（Unix 秒级时间戳）", nullable = true)
    val finishedAt: Long?,
)

@Schema(description = "工作流节点属性配置项 Schema")
data class WorkflowNodePropertySchema(
    @field:Schema(description = "配置字段键名", example = "cron")
    val name: String,
    @field:Schema(description = "字段显示标签", example = "Cron 表达式")
    val label: String,
    @field:Schema(description = "字段类型（string / number / boolean / device）", example = "string")
    val type: String,
    @field:Schema(description = "是否必填")
    val required: Boolean = false,
    @field:Schema(description = "默认值", nullable = true)
    val defaultValue: Any? = null,
    @field:Schema(description = "字段说明")
    val description: String = "",
    @field:Schema(description = "输入占位提示", nullable = true)
    val placeholder: String? = null,
)

/**
 * 工作流内置节点类型元数据描述，供前端动态渲染节点面板与属性检查器。
 *
 * @property type 节点类型标识
 * @property kind 节点分类（TRIGGER / ACTION）
 * @property typeVersion 当前支持版本号
 * @property displayName 显示名称
 * @property description 功能说明
 * @property inputs 输入端口列表
 * @property outputs 输出端口列表
 * @property properties 配置字段 Schema 列表
 */
@Schema(description = "工作流节点类型目录项")
data class WorkflowNodeTypeDescriptor(
    @field:Schema(description = "节点类型标识", example = "device.shell")
    val type: String,
    @field:Schema(description = "节点分类")
    val kind: WorkflowNodeKind,
    @field:Schema(description = "节点配置版本号", example = "1")
    val typeVersion: Int = 1,
    @field:Schema(description = "节点显示名称")
    val displayName: String,
    @field:Schema(description = "节点功能说明")
    val description: String,
    @field:Schema(description = "输入端口标识列表")
    val inputs: List<String>,
    @field:Schema(description = "输出端口标识列表")
    val outputs: List<String>,
    @field:Schema(description = "配置参数 Schema 列表")
    val properties: List<WorkflowNodePropertySchema>,
)

/**
 * 工作流详情响应载荷。
 *
 * @property id 工作流唯一标识
 * @property name 工作流名称
 * @property description 工作流描述
 * @property nodes 节点列表
 * @property edges 有向边列表
 * @property createdAt 创建时间（Unix 秒）
 * @property updatedAt 最近更新时间（Unix 秒）
 */
@Schema(description = "工作流详情")
data class WorkflowDetailResponse(
    @field:Schema(description = "工作流唯一标识")
    val id: String,
    @field:Schema(description = "工作流名称")
    val name: String,
    @field:Schema(description = "工作流描述", nullable = true)
    val description: String?,
    @field:Schema(description = "是否启用")
    val active: Boolean,
    @field:Schema(description = "画布节点列表")
    val nodes: List<WorkflowNode>,
    @field:Schema(description = "节点连线列表")
    val edges: List<WorkflowEdge>,
    @field:Schema(description = "创建时间（Unix 秒级时间戳）")
    val createdAt: Long,
    @field:Schema(description = "最近更新时间（Unix 秒级时间戳）")
    val updatedAt: Long,
)

/**
 * 工作流运行摘要响应载荷。
 *
 * @property runId 运行实例唯一标识
 * @property workflowId 所属工作流 ID
 * @property status 运行状态
 * @property error 失败原因（可选）
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 结束时间（Unix 秒，未结束时为 `null`）
 * @property triggerType 触发器类型（可选）
 * @property runNumber 工作流内运行序号（可选）
 * @property runName 单次运行名称（可选）
 */
@Schema(description = "工作流运行摘要")
data class WorkflowRunSummaryResponse(
    @field:Schema(description = "运行实例唯一标识")
    val runId: String,
    @field:Schema(description = "所属工作流 ID")
    val workflowId: String,
    @field:Schema(description = "运行状态", example = "SUCCEEDED")
    val status: String,
    @field:Schema(description = "失败原因", nullable = true)
    val error: String?,
    @field:Schema(description = "开始时间（Unix 秒级时间戳）")
    val startedAt: Long,
    @field:Schema(description = "结束时间（Unix 秒级时间戳）", nullable = true)
    val finishedAt: Long?,
    @field:Schema(description = "触发器类型", nullable = true)
    val triggerType: String? = null,
    @field:Schema(description = "工作流内运行序号", nullable = true)
    val runNumber: Int? = null,
    @field:Schema(description = "单次运行名称", nullable = true)
    val runName: String? = null,
)

/**
 * 全局工作流运行摘要响应载荷（附带工作流名称）。
 *
 * @property runId 运行实例唯一标识
 * @property workflowId 所属工作流 ID
 * @property workflowName 所属工作流名称
 * @property status 运行状态
 * @property error 失败原因（可选）
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 结束时间（Unix 秒，未结束时为 `null`）
 * @property triggerType 触发器类型（可选）
 * @property runNumber 工作流内运行序号（可选）
 * @property runName 单次运行名称（可选）
 */
@Schema(description = "全局工作流运行摘要")
data class GlobalWorkflowRunSummaryResponse(
    @field:Schema(description = "运行实例唯一标识")
    val runId: String,
    @field:Schema(description = "所属工作流 ID")
    val workflowId: String,
    @field:Schema(description = "所属工作流名称")
    val workflowName: String,
    @field:Schema(description = "运行状态", example = "SUCCEEDED")
    val status: String,
    @field:Schema(description = "失败原因", nullable = true)
    val error: String?,
    @field:Schema(description = "开始时间（Unix 秒级时间戳）")
    val startedAt: Long,
    @field:Schema(description = "结束时间（Unix 秒级时间戳）", nullable = true)
    val finishedAt: Long?,
    @field:Schema(description = "触发器类型", nullable = true)
    val triggerType: String? = null,
    @field:Schema(description = "工作流内运行序号", nullable = true)
    val runNumber: Int? = null,
    @field:Schema(description = "单次运行名称", nullable = true)
    val runName: String? = null,
)

/**
 * 节点运行状态响应载荷。
 *
 * @property nodeId 节点 ID
 * @property nodeType 节点类型
 * @property taskId 关联设备任务 ID（可选）
 * @property status 节点状态
 * @property output 节点输出对象（可选）
 * @property error 失败原因（可选）
 * @property startedAt 开始时间（Unix 秒，可选）
 * @property finishedAt 结束时间（Unix 秒，可选）
 */
@Schema(description = "工作流节点运行状态")
data class WorkflowNodeRunResponse(
    @field:Schema(description = "节点 ID")
    val nodeId: String,
    @field:Schema(description = "节点显示名称", nullable = true)
    val nodeLabel: String? = null,
    @field:Schema(description = "节点类型")
    val nodeType: String,
    @field:Schema(description = "关联设备任务 ID", nullable = true)
    val taskId: String?,
    @field:Schema(description = "节点状态", example = "SUCCEEDED")
    val status: String,
    @field:Schema(description = "节点输出载荷", nullable = true)
    val output: Map<String, Any?>?,
    @field:Schema(description = "错误信息", nullable = true)
    val error: String?,
    @field:Schema(description = "开始时间（Unix 秒级时间戳）", nullable = true)
    val startedAt: Long?,
    @field:Schema(description = "结束时间（Unix 秒级时间戳）", nullable = true)
    val finishedAt: Long?,
)

/**
 * 工作流运行详情响应载荷。
 *
 * @property runId 运行实例唯一标识
 * @property workflowId 所属工作流 ID
 * @property status 运行状态
 * @property error 失败原因（可选）
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 结束时间（Unix 秒，可选）
 * @property triggerType 触发器类型（可选）
 * @property runNumber 工作流内运行序号（可选）
 * @property runName 单次运行名称（可选）
 * @property nodes 各节点运行状态列表
 */
@Schema(description = "工作流运行详情")
data class WorkflowRunDetailResponse(
    @field:Schema(description = "运行实例唯一标识")
    val runId: String,
    @field:Schema(description = "所属工作流 ID")
    val workflowId: String,
    @field:Schema(description = "运行状态", example = "RUNNING")
    val status: String,
    @field:Schema(description = "失败原因", nullable = true)
    val error: String?,
    @field:Schema(description = "开始时间（Unix 秒级时间戳）")
    val startedAt: Long,
    @field:Schema(description = "结束时间（Unix 秒级时间戳）", nullable = true)
    val finishedAt: Long?,
    @field:Schema(description = "触发器类型", nullable = true)
    val triggerType: String? = null,
    @field:Schema(description = "工作流内运行序号", nullable = true)
    val runNumber: Int? = null,
    @field:Schema(description = "单次运行名称", nullable = true)
    val runName: String? = null,
    @field:Schema(description = "各节点运行状态列表")
    val nodes: List<WorkflowNodeRunResponse>,
)

/**
 * 工作流定义管理 REST 接口控制器，供 `console` 画布加载与保存节点流。
 */
@Tag(name = "Workflow", description = "节点式工作流定义与管理接口")
@SecurityRequirement(name = OpenApiConfiguration.BEARER_AUTH_SCHEME)
@RestController
@RequestMapping("/api/v1/workflows")
class WorkflowController(
    private val workflowMapper: WorkflowMapper,
    private val workflowRunMapper: WorkflowRunMapper,
    private val workflowRunner: WorkflowRunner,
    private val workflowTriggerEngine: WorkflowTriggerEngine,
    private val workflowRunEventBroadcaster: WorkflowRunEventBroadcaster,
    private val i18n: I18n,
    private val objectMapper: ObjectMapper,
    private val responseFactory: ApiResponseFactory,
) {
    /**
     * 获取当前引擎支持的内置节点类型目录与参数 Schema（供 `console` 动态渲染节点面板与属性表单）。
     *
     * @return 节点类型元数据列表
     */
    @Operation(summary = "查询节点类型目录", description = "需要管理员 Bearer 令牌鉴权；返回支持的触发器与动作节点类型、端口及配置 Schema。")
    @GetMapping("/node-types")
    fun listNodeTypes(): ApiResponse<List<WorkflowNodeTypeDescriptor>> =
        responseFactory.ok(
            listOf(
                WorkflowNodeTypeDescriptor(
                    type = WorkflowNodeTypes.TRIGGER_MANUAL,
                    kind = WorkflowNodeKind.TRIGGER,
                    typeVersion = 1,
                    displayName = i18n.getMessage("workflow.node_type.trigger_manual.name"),
                    description = i18n.getMessage("workflow.node_type.trigger_manual.desc"),
                    inputs = emptyList(),
                    outputs = listOf(DEFAULT_HANDLE),
                    properties = emptyList(),
                ),
                WorkflowNodeTypeDescriptor(
                    type = WorkflowNodeTypes.TRIGGER_SCHEDULE,
                    kind = WorkflowNodeKind.TRIGGER,
                    typeVersion = 1,
                    displayName = i18n.getMessage("workflow.node_type.trigger_schedule.name"),
                    description = i18n.getMessage("workflow.node_type.trigger_schedule.desc"),
                    inputs = emptyList(),
                    outputs = listOf(DEFAULT_HANDLE),
                    properties =
                        listOf(
                            WorkflowNodePropertySchema(
                                name = "cron",
                                label = i18n.getMessage("workflow.node_prop.cron.label"),
                                type = "string",
                                required = true,
                                defaultValue = "0 */5 * * * *",
                                description = i18n.getMessage("workflow.node_prop.cron.desc"),
                                placeholder = "0 */5 * * * *",
                            ),
                            WorkflowNodePropertySchema(
                                name = "timezone",
                                label = i18n.getMessage("workflow.node_prop.timezone.label"),
                                type = "string",
                                required = false,
                                defaultValue = null,
                                description = i18n.getMessage("workflow.node_prop.timezone.desc"),
                                placeholder = "Asia/Shanghai",
                            ),
                        ),
                ),
                WorkflowNodeTypeDescriptor(
                    type = WorkflowNodeTypes.DEVICE_SHELL,
                    kind = WorkflowNodeKind.ACTION,
                    typeVersion = 1,
                    displayName = i18n.getMessage("workflow.node_type.device_shell.name"),
                    description = i18n.getMessage("workflow.node_type.device_shell.desc"),
                    inputs = listOf(DEFAULT_HANDLE),
                    outputs = listOf(DEFAULT_HANDLE),
                    properties =
                        listOf(
                            WorkflowNodePropertySchema(
                                name = "deviceId",
                                label = i18n.getMessage("workflow.node_prop.device_id.label"),
                                type = "device",
                                required = true,
                                description = i18n.getMessage("workflow.node_prop.device_id.desc"),
                            ),
                            WorkflowNodePropertySchema(
                                name = "script",
                                label = i18n.getMessage("workflow.node_prop.script.label"),
                                type = "string",
                                required = true,
                                description = i18n.getMessage("workflow.node_prop.script.desc"),
                                placeholder = "echo hello",
                            ),
                            WorkflowNodePropertySchema(
                                name = "timeoutSeconds",
                                label = i18n.getMessage("workflow.node_prop.timeout_seconds.label"),
                                type = "number",
                                required = false,
                                defaultValue = DeviceTaskDispatcher.DEFAULT_TIMEOUT_SECONDS,
                                description = i18n.getMessage("workflow.node_prop.timeout_seconds.desc"),
                            ),
                        ),
                ),
                WorkflowNodeTypeDescriptor(
                    type = WorkflowNodeTypes.LOGIC_IF,
                    kind = WorkflowNodeKind.ACTION,
                    typeVersion = 1,
                    displayName = i18n.getMessage("workflow.node_type.logic_if.name"),
                    description = i18n.getMessage("workflow.node_type.logic_if.desc"),
                    inputs = listOf(DEFAULT_HANDLE),
                    outputs = listOf("true", "false"),
                    properties =
                        listOf(
                            WorkflowNodePropertySchema(
                                name = "left",
                                label = i18n.getMessage("workflow.node_prop.if_left.label"),
                                type = "string",
                                required = true,
                                defaultValue = "{{ \$input.exitCode }}",
                                description = i18n.getMessage("workflow.node_prop.if_left.desc"),
                                placeholder = "{{ \$input.exitCode }}",
                            ),
                            WorkflowNodePropertySchema(
                                name = "operator",
                                label = i18n.getMessage("workflow.node_prop.if_operator.label"),
                                type = "string",
                                required = true,
                                defaultValue = "equals",
                                description = i18n.getMessage("workflow.node_prop.if_operator.desc"),
                            ),
                            WorkflowNodePropertySchema(
                                name = "right",
                                label = i18n.getMessage("workflow.node_prop.if_right.label"),
                                type = "string",
                                required = false,
                                defaultValue = "0",
                                description = i18n.getMessage("workflow.node_prop.if_right.desc"),
                                placeholder = "0",
                            ),
                        ),
                ),
            ),
        )

    /**
     * 跨工作流查询全局运行历史（按开始时间倒序），供全局运行中心视图使用。
     *
     * @param status 可选运行状态筛选（`RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED`）
     * @param workflowId 可选所属工作流 ID 筛选
     * @param limit 返回条数上限（默认 `50`，最大 `200`）
     * @return 全局运行摘要列表
     */
    @Operation(summary = "查询全局运行历史", description = "需要管理员 Bearer 令牌鉴权；跨工作流按开始时间倒序返回运行记录，支持状态与工作流过滤。")
    @GetMapping("/runs")
    fun listAllWorkflowRuns(
        @Parameter(description = "运行状态筛选（RUNNING / SUCCEEDED / FAILED / CANCELLED）")
        @RequestParam(required = false) status: String? = null,
        @Parameter(description = "按工作流 ID 筛选")
        @RequestParam(required = false) workflowId: String? = null,
        @Parameter(description = "最大返回条数（1-200，默认 50）")
        @RequestParam(required = false, defaultValue = "50") limit: Int = DEFAULT_RUNS_LIMIT,
    ): ApiResponse<List<GlobalWorkflowRunSummaryResponse>> {
        val normalizedStatus = status?.trim()?.takeIf { it.isNotEmpty() }?.uppercase()
        if (normalizedStatus != null && WorkflowRunStatus.entries.none { it.name == normalizedStatus }) {
            return responseFactory.error(WorkflowErrorCode.INVALID_WORKFLOW_REQUEST)
        }
        val normalizedWorkflowId = workflowId?.trim()?.takeIf { it.isNotEmpty() }
        val boundedLimit = limit.coerceIn(1, MAX_RUNS_LIMIT)
        return responseFactory.ok(
            workflowRunMapper.listAllRuns(normalizedStatus, normalizedWorkflowId, boundedLimit).map {
                GlobalWorkflowRunSummaryResponse(
                    runId = it.runId,
                    workflowId = it.workflowId,
                    workflowName = it.workflowName,
                    status = it.status,
                    error = it.error,
                    startedAt = it.startedAt,
                    finishedAt = it.finishedAt,
                    triggerType = it.triggerType,
                    runNumber = it.runNumber,
                    runName = it.runName,
                )
            },
        )
    }

    /**
     * 按最近更新时间倒序查询全部工作流列表。
     *
     * @return 工作流列表响应
     */
    @Operation(summary = "查询工作流列表", description = "需要管理员 Bearer 令牌鉴权；按最近更新时间倒序返回工作流摘要。")
    @GetMapping
    fun listWorkflows(): ApiResponse<List<WorkflowSummaryResponse>> {
        val recentRunsByWorkflow =
            workflowRunMapper
                .listRecentRunsPerWorkflow(RECENT_RUNS_PER_WORKFLOW_LIMIT)
                .groupBy { it.workflowId }
        return responseFactory.ok(
            workflowMapper.listAll().map { record ->
                val nodes = objectMapper.readValue(record.nodesJson, NODE_LIST_TYPE)
                val triggerTypes =
                    nodes
                        .filter { WorkflowNodeTypes.isTrigger(it.type) }
                        .map { it.type }
                        .distinct()
                val recentRuns =
                    recentRunsByWorkflow[record.id].orEmpty().map { run ->
                        WorkflowRecentRunItem(
                            runId = run.runId,
                            runNumber = run.runNumber,
                            runName = run.runName,
                            status = run.status,
                            startedAt = run.startedAt,
                            finishedAt = run.finishedAt,
                        )
                    }
                val latestRun = recentRuns.lastOrNull()
                WorkflowSummaryResponse(
                    id = record.id,
                    name = record.name,
                    description = record.description,
                    active = record.active,
                    nodeCount = nodes.size,
                    triggerTypes = triggerTypes,
                    lastRunStatus = latestRun?.status,
                    lastRunAt = latestRun?.startedAt,
                    recentRuns = recentRuns,
                    updatedAt = record.updatedAt,
                )
            },
        )
    }

    /**
     * 创建新的工作流定义。
     *
     * @param request 保存工作流请求体
     * @return 创建成功返回工作流详情（HTTP 201）
     */
    @Operation(summary = "创建工作流", description = "需要管理员 Bearer 令牌鉴权；校验节点与连线合法性后保存工作流定义。")
    @PostMapping
    fun createWorkflow(
        @RequestBody request: SaveWorkflowRequest,
    ): ApiResponse<WorkflowDetailResponse> {
        val name = request.name.trim()
        if (!isValidWorkflowGraph(name, request.nodes, request.edges)) {
            return responseFactory.error(WorkflowErrorCode.INVALID_WORKFLOW_REQUEST)
        }

        val id = UUID.randomUUID().toString()
        val now = Instant.now().epochSecond
        val description = request.description?.trim()?.takeIf { it.isNotEmpty() }
        val active = request.active ?: true
        val nodesJson = objectMapper.writeValueAsString(request.nodes)
        val edgesJson = objectMapper.writeValueAsString(request.edges)

        workflowMapper.insert(
            id = id,
            name = name,
            description = description,
            nodesJson = nodesJson,
            edgesJson = edgesJson,
            active = active,
            createdAt = now,
            updatedAt = now,
        )
        workflowTriggerEngine.syncWorkflow(id)

        return responseFactory.created(
            WorkflowDetailResponse(
                id = id,
                name = name,
                description = description,
                active = active,
                nodes = request.nodes,
                edges = request.edges,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    /**
     * 按工作流 ID 查询完整画布定义。
     *
     * @param id 工作流唯一标识
     * @return 工作流详情，不存在时返回 404
     */
    @Operation(summary = "查询工作流详情", description = "需要管理员 Bearer 令牌鉴权；返回工作流完整节点与连线定义。")
    @GetMapping("/{id}")
    fun getWorkflow(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
    ): ApiResponse<WorkflowDetailResponse> {
        val record =
            workflowMapper.findById(id)
                ?: return responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND)
        return responseFactory.ok(toDetailResponse(record))
    }

    /**
     * 全量更新工作流定义与画布节点连线。
     *
     * @param id 工作流唯一标识
     * @param request 保存工作流请求体
     * @return 更新后的工作流详情，不存在时返回 404
     */
    @Operation(summary = "更新工作流", description = "需要管理员 Bearer 令牌鉴权；校验后更新工作流名称、描述、节点与连线。")
    @PutMapping("/{id}")
    fun updateWorkflow(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
        @RequestBody request: SaveWorkflowRequest,
    ): ApiResponse<WorkflowDetailResponse> {
        val existing =
            workflowMapper.findById(id)
                ?: return responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND)

        val name = request.name.trim()
        if (!isValidWorkflowGraph(name, request.nodes, request.edges)) {
            return responseFactory.error(WorkflowErrorCode.INVALID_WORKFLOW_REQUEST)
        }

        val now = Instant.now().epochSecond
        val description = request.description?.trim()?.takeIf { it.isNotEmpty() }
        val active = request.active ?: existing.active
        val nodesJson = objectMapper.writeValueAsString(request.nodes)
        val edgesJson = objectMapper.writeValueAsString(request.edges)

        workflowMapper.update(
            id = id,
            name = name,
            description = description,
            nodesJson = nodesJson,
            edgesJson = edgesJson,
            active = active,
            updatedAt = now,
        )
        workflowTriggerEngine.syncWorkflow(id)

        return responseFactory.ok(
            WorkflowDetailResponse(
                id = id,
                name = name,
                description = description,
                active = active,
                nodes = request.nodes,
                edges = request.edges,
                createdAt = existing.createdAt,
                updatedAt = now,
            ),
        )
    }

    /**
     * 快捷切换工作流启用/停用状态，并实时同步定时触发器注册。
     *
     * @param id 工作流唯一标识
     * @param request 启用状态请求体
     * @return 更新后的工作流详情，不存在时返回 404
     */
    @Operation(summary = "切换工作流启用状态", description = "需要管理员 Bearer 令牌鉴权；快速启用或停用工作流并同步定时触发器。")
    @PatchMapping("/{id}/active")
    fun setWorkflowActive(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
        @RequestBody request: SetWorkflowActiveRequest,
    ): ApiResponse<WorkflowDetailResponse> {
        if (workflowMapper.findById(id) == null) {
            return responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND)
        }
        val now = Instant.now().epochSecond
        workflowMapper.updateActive(id = id, active = request.active, updatedAt = now)
        workflowTriggerEngine.syncWorkflow(id)
        val updated =
            workflowMapper.findById(id)
                ?: return responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND)
        return responseFactory.ok(toDetailResponse(updated))
    }

    /**
     * 按工作流 ID 删除工作流定义。
     *
     * @param id 工作流唯一标识
     * @return 删除成功返回 `OK`，不存在时返回 404
     */
    @Operation(summary = "删除工作流", description = "需要管理员 Bearer 令牌鉴权；移除指定工作流定义。")
    @DeleteMapping("/{id}")
    fun deleteWorkflow(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
    ): ApiResponse<Unit> {
        if (workflowMapper.deleteById(id) <= 0) {
            return responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND)
        }
        workflowTriggerEngine.unscheduleWorkflow(id)
        return responseFactory.ok()
    }

    /**
     * 触发执行指定工作流，创建运行实例并推进可执行节点。
     *
     * @param id 工作流唯一标识
     * @return 运行实例详情（HTTP 201）
     */
    @Operation(summary = "触发工作流运行", description = "需要管理员 Bearer 令牌鉴权；校验 DAG 无环后启动工作流并下发就绪节点。")
    @PostMapping("/{id}/runs")
    fun triggerWorkflowRun(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
        @RequestBody(required = false) request: TriggerWorkflowRunRequest? = null,
    ): ApiResponse<WorkflowRunDetailResponse> {
        val triggerNodeId = request?.triggerNodeId?.trim()?.takeIf { it.isNotEmpty() }
        val runName = request?.runName?.trim()?.takeIf { it.isNotEmpty() }
        val detail =
            try {
                workflowRunner.startRun(
                    workflowId = id,
                    triggerNodeId = triggerNodeId,
                    runName = runName,
                )
            } catch (ex: WorkflowRunException) {
                return responseFactory.error(ex.errorCode)
            }
        return responseFactory.created(toRunDetailResponse(detail))
    }

    /**
     * 查询指定工作流的历史运行列表（按开始时间倒序）。
     *
     * @param id 工作流唯一标识
     * @param status 可选运行状态筛选（`RUNNING` / `SUCCEEDED` / `FAILED`）
     * @param limit 返回条数上限（默认 `50`，最大 `200`）
     * @return 运行摘要列表，工作流不存在时返回 404
     */
    @Operation(summary = "查询工作流运行列表", description = "需要管理员 Bearer 令牌鉴权；按开始时间倒序返回指定工作流的运行记录，支持状态与条数筛选。")
    @GetMapping("/{id}/runs")
    fun listWorkflowRuns(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
        @Parameter(description = "运行状态筛选（RUNNING / SUCCEEDED / FAILED）")
        @RequestParam(required = false) status: String? = null,
        @Parameter(description = "最大返回条数（1-200，默认 50）")
        @RequestParam(required = false, defaultValue = "50") limit: Int = DEFAULT_RUNS_LIMIT,
    ): ApiResponse<List<WorkflowRunSummaryResponse>> {
        if (workflowMapper.findById(id) == null) {
            return responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND)
        }
        val normalizedStatus = status?.trim()?.takeIf { it.isNotEmpty() }?.uppercase()
        if (normalizedStatus != null && WorkflowRunStatus.entries.none { it.name == normalizedStatus }) {
            return responseFactory.error(WorkflowErrorCode.INVALID_WORKFLOW_REQUEST)
        }
        val boundedLimit = limit.coerceIn(1, MAX_RUNS_LIMIT)
        return responseFactory.ok(
            workflowRunMapper.listRunsByWorkflowId(id, normalizedStatus, boundedLimit).map {
                WorkflowRunSummaryResponse(
                    runId = it.runId,
                    workflowId = it.workflowId,
                    status = it.status,
                    error = it.error,
                    startedAt = it.startedAt,
                    finishedAt = it.finishedAt,
                    triggerType = it.triggerType,
                    runNumber = it.runNumber,
                    runName = it.runName,
                )
            },
        )
    }

    /**
     * 查询指定工作流单次运行的详细状态与各节点输出。
     *
     * @param id 工作流唯一标识
     * @param runId 运行实例 ID
     * @return 运行详情，不存在时返回 404
     */
    @Operation(summary = "查询工作流运行详情", description = "需要管理员 Bearer 令牌鉴权；返回运行实例及各节点执行状态与输出。")
    @GetMapping("/{id}/runs/{runId}")
    fun getWorkflowRun(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
        @Parameter(description = "运行实例唯一标识")
        @PathVariable runId: String,
    ): ApiResponse<WorkflowRunDetailResponse> {
        val detail =
            workflowRunner.getRunDetail(id, runId)
                ?: return responseFactory.error(WorkflowErrorCode.WORKFLOW_RUN_NOT_FOUND)
        return responseFactory.ok(toRunDetailResponse(detail))
    }

    /**
     * 取消正在运行的工作流实例并向活跃设备任务发送取消指令。
     *
     * @param id 工作流唯一标识
     * @param runId 运行实例 ID
     * @return 更新后的运行详情，不存在时返回 404
     */
    @Operation(summary = "取消工作流运行", description = "需要管理员 Bearer 令牌鉴权；中止运行中的工作流并通知设备终止任务。")
    @PostMapping("/{id}/runs/{runId}/cancel")
    fun cancelWorkflowRun(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
        @Parameter(description = "运行实例唯一标识")
        @PathVariable runId: String,
    ): ApiResponse<WorkflowRunDetailResponse> {
        val detail =
            workflowRunner.cancelRun(id, runId)
                ?: return responseFactory.error(WorkflowErrorCode.WORKFLOW_RUN_NOT_FOUND)
        return responseFactory.ok(toRunDetailResponse(detail))
    }

    /**
     * 订阅指定工作流的实时执行事件流（SSE），实时推送运行与节点状态变化。
     *
     * @param id 工作流唯一标识
     * @param runId 可选运行实例过滤 ID
     * @return SSE 事件流；工作流不存在时返回 404 JSON 错误响应
     */
    @Operation(summary = "订阅工作流实时执行事件流", description = "需要管理员 Bearer 令牌鉴权；通过 SSE 推送运行启动、节点状态变更与运行结束事件。")
    @GetMapping("/{id}/events", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun streamWorkflowEvents(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
        @Parameter(description = "可选运行实例过滤 ID")
        @RequestParam(required = false) runId: String? = null,
    ): ResponseEntity<Any> {
        if (workflowMapper.findById(id) == null) {
            return ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .contentType(MediaType(MediaType.APPLICATION_JSON, Charsets.UTF_8))
                .body(responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND))
        }
        return ResponseEntity
            .ok()
            .contentType(MediaType.TEXT_EVENT_STREAM)
            .body(workflowRunEventBroadcaster.subscribe(workflowId = id, runId = runId))
    }

    /**
     * 校验工作流名称、节点 ID 唯一性及连线端点合法性（禁止自环或悬空引用）。
     *
     * @param name 已裁剪的工作流名称
     * @param nodes 节点列表
     * @param edges 有向边列表
     * @return 校验通过返回 `true`
     */
    private fun isValidWorkflowGraph(
        name: String,
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
    ): Boolean {
        if (name.isEmpty()) {
            return false
        }
        val nodeIds = HashSet<String>(nodes.size)
        val triggerIds = HashSet<String>()
        for (node in nodes) {
            val nodeId = node.id.trim()
            if (nodeId.isEmpty() || node.type.isBlank() || node.typeVersion < 1 || !nodeIds.add(nodeId)) {
                return false
            }
            if (node.type.startsWith("trigger.") && !workflowTriggerEngine.validateTriggerNode(node)) {
                return false
            }
            if (node.type == WorkflowNodeTypes.LOGIC_IF && !isValidIfNode(node)) {
                return false
            }
            if (WorkflowNodeTypes.isTrigger(node.type)) {
                triggerIds.add(nodeId)
            }
        }
        if (triggerIds.isEmpty()) {
            return false
        }

        val outgoing = HashMap<String, MutableList<String>>()
        val incomingCount = HashMap<String, Int>()
        for (edge in edges) {
            val source = edge.source.trim()
            val target = edge.target.trim()
            if (source.isEmpty() || target.isEmpty() || source == target) {
                return false
            }
            if (!nodeIds.contains(source) || !nodeIds.contains(target)) {
                return false
            }
            // 触发器只能作为起点，不能拥有上游入边
            if (triggerIds.contains(target)) {
                return false
            }
            outgoing.computeIfAbsent(source) { ArrayList() }.add(target)
            incomingCount[target] = (incomingCount[target] ?: 0) + 1
        }

        // 所有非触发器节点必须存在前置连线，且必须从至少一个触发器可达（多源 BFS）
        for (nodeId in nodeIds) {
            if (!triggerIds.contains(nodeId) && (incomingCount[nodeId] ?: 0) == 0) {
                return false
            }
        }
        val visited = HashSet<String>(nodeIds.size)
        val queue = ArrayDeque<String>(triggerIds.size)
        for (triggerId in triggerIds) {
            visited.add(triggerId)
            queue.addLast(triggerId)
        }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (next in outgoing[current].orEmpty()) {
                if (visited.add(next)) {
                    queue.addLast(next)
                }
            }
        }
        return visited.size == nodeIds.size
    }

    /**
     * 校验 `logic.if` 条件分支节点的操作符与正则表达式合法性。
     *
     * @param node 条件分支节点定义
     * @return 校验通过返回 `true`
     */
    private fun isValidIfNode(node: WorkflowNode): Boolean {
        val operator = (node.config["operator"] as? String)?.trim()?.ifEmpty { "equals" } ?: "equals"
        if (!SUPPORTED_IF_OPERATORS.contains(operator)) {
            return false
        }
        if (operator == "regex") {
            val pattern = (node.config["right"] as? String).orEmpty()
            if (runCatching { Regex(pattern) }.isFailure) {
                return false
            }
        }
        return true
    }

    /**
     * 将数据库记录反序列化为工作流详情响应。
     *
     * @param record 数据库工作流记录
     * @return 工作流详情响应对象
     */
    private fun toDetailResponse(record: WorkflowRecord): WorkflowDetailResponse {
        val nodes = objectMapper.readValue(record.nodesJson, NODE_LIST_TYPE)
        val edges = objectMapper.readValue(record.edgesJson, EDGE_LIST_TYPE)
        return WorkflowDetailResponse(
            id = record.id,
            name = record.name,
            description = record.description,
            active = record.active,
            nodes = nodes,
            edges = edges,
            createdAt = record.createdAt,
            updatedAt = record.updatedAt,
        )
    }

    /**
     * 将工作流运行详情领域对象转换为响应体，并补充各节点显示名称。
     *
     * @param detail 工作流运行详情
     * @return 运行详情响应对象
     */
    private fun toRunDetailResponse(detail: WorkflowRunDetail): WorkflowRunDetailResponse {
        // 运行记录未冗余存储节点显示名称，需从当前工作流定义反查映射
        val labelByNodeId =
            workflowMapper
                .findById(detail.run.workflowId)
                ?.let { wf -> objectMapper.readValue(wf.nodesJson, NODE_LIST_TYPE) }
                ?.associate { it.id to it.label.trim().takeIf { lbl -> lbl.isNotEmpty() } }
                .orEmpty()
        val triggerType =
            detail.run.triggerType
                ?: detail.nodeRuns
                    .firstOrNull {
                        it.nodeType.startsWith("trigger.") && it.status == WorkflowNodeStatus.SUCCEEDED.name
                    }?.nodeType
        return WorkflowRunDetailResponse(
            runId = detail.run.runId,
            workflowId = detail.run.workflowId,
            status = detail.run.status,
            error = detail.run.error,
            startedAt = detail.run.startedAt,
            finishedAt = detail.run.finishedAt,
            triggerType = triggerType,
            runNumber = detail.run.runNumber,
            runName = detail.run.runName,
            nodes =
                detail.nodeRuns.map { nodeRun ->
                    val output = nodeRun.outputJson?.let { objectMapper.readValue(it, OUTPUT_MAP_TYPE) }
                    WorkflowNodeRunResponse(
                        nodeId = nodeRun.nodeId,
                        nodeLabel = labelByNodeId[nodeRun.nodeId],
                        nodeType = nodeRun.nodeType,
                        taskId = nodeRun.taskId,
                        status = nodeRun.status,
                        output = output,
                        error = nodeRun.error,
                        startedAt = nodeRun.startedAt,
                        finishedAt = nodeRun.finishedAt,
                    )
                },
        )
    }

    companion object {
        private const val DEFAULT_HANDLE = "default"
        private const val DEFAULT_RUNS_LIMIT = 50
        private const val MAX_RUNS_LIMIT = 200
        private const val RECENT_RUNS_PER_WORKFLOW_LIMIT = 20
        private val SUPPORTED_IF_OPERATORS =
            setOf("equals", "not_equals", "contains", "not_contains", "regex", "gt", "lt")
        private val NODE_LIST_TYPE = object : TypeReference<List<WorkflowNode>>() {}
        private val EDGE_LIST_TYPE = object : TypeReference<List<WorkflowEdge>>() {}
        private val OUTPUT_MAP_TYPE = object : TypeReference<Map<String, Any?>>() {}
    }
}
