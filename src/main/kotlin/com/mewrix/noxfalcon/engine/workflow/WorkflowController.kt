package com.mewrix.noxfalcon.engine.workflow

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
import org.springframework.scheduling.support.CronExpression
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * 工作流节点分类：将触发器节点与普通执行节点明确区分为独立类别。
 */
enum class WorkflowNodeKind {
    /** 触发器节点（工作流唯一入口，仅支持手动与定时触发）。 */
    TRIGGER,

    /** 动作执行节点（如设备 Shell 执行）。 */
    ACTION,
}

/**
 * 工作流内置节点类型常量与分类工具。
 */
object WorkflowNodeTypes {
    const val TRIGGER_MANUAL = "trigger.manual"
    const val TRIGGER_SCHEDULE = "trigger.schedule"
    const val DEVICE_SHELL = "device.shell"

    /** 当前支持的触发器类型集合（手动、定时）。 */
    val TRIGGER_TYPES = setOf(TRIGGER_MANUAL, TRIGGER_SCHEDULE)

    /**
     * 判断节点类型是否属于触发器类别。
     *
     * @param type 节点类型标识
     * @return 属于触发器返回 `true`
     */
    fun isTrigger(type: String): Boolean = TRIGGER_TYPES.contains(type)

    /**
     * 解析节点类型所属分类。
     *
     * @param type 节点类型标识
     * @return [WorkflowNodeKind] 枚举值
     */
    fun kindOf(type: String): WorkflowNodeKind =
        if (isTrigger(type)) {
            WorkflowNodeKind.TRIGGER
        } else {
            WorkflowNodeKind.ACTION
        }
}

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
)

/**
 * 工作流列表项响应载荷。
 *
 * @property id 工作流唯一标识
 * @property name 工作流名称
 * @property description 工作流描述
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
    @field:Schema(description = "最近更新时间（Unix 秒级时间戳）")
    val updatedAt: Long,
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
    private val workflowTriggerScheduler: WorkflowTriggerScheduler,
    private val objectMapper: ObjectMapper,
    private val responseFactory: ApiResponseFactory,
) {
    /**
     * 按最近更新时间倒序查询全部工作流列表。
     *
     * @return 工作流列表响应
     */
    @Operation(summary = "查询工作流列表", description = "需要管理员 Bearer 令牌鉴权；按最近更新时间倒序返回工作流摘要。")
    @GetMapping
    fun listWorkflows(): ApiResponse<List<WorkflowSummaryResponse>> =
        responseFactory.ok(
            workflowMapper.listAll().map {
                WorkflowSummaryResponse(
                    id = it.id,
                    name = it.name,
                    description = it.description,
                    updatedAt = it.updatedAt,
                )
            },
        )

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
        val nodesJson = objectMapper.writeValueAsString(request.nodes)
        val edgesJson = objectMapper.writeValueAsString(request.edges)

        workflowMapper.insert(
            id = id,
            name = name,
            description = description,
            nodesJson = nodesJson,
            edgesJson = edgesJson,
            createdAt = now,
            updatedAt = now,
        )
        workflowTriggerScheduler.syncWorkflow(id)

        return responseFactory.created(
            WorkflowDetailResponse(
                id = id,
                name = name,
                description = description,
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
        val nodesJson = objectMapper.writeValueAsString(request.nodes)
        val edgesJson = objectMapper.writeValueAsString(request.edges)

        workflowMapper.update(
            id = id,
            name = name,
            description = description,
            nodesJson = nodesJson,
            edgesJson = edgesJson,
            updatedAt = now,
        )
        workflowTriggerScheduler.syncWorkflow(id)

        return responseFactory.ok(
            WorkflowDetailResponse(
                id = id,
                name = name,
                description = description,
                nodes = request.nodes,
                edges = request.edges,
                createdAt = existing.createdAt,
                updatedAt = now,
            ),
        )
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
        workflowTriggerScheduler.unscheduleWorkflow(id)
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
    ): ApiResponse<WorkflowRunDetailResponse> {
        val detail =
            try {
                workflowRunner.startRun(id)
            } catch (ex: WorkflowRunException) {
                return responseFactory.error(ex.errorCode)
            }
        return responseFactory.created(toRunDetailResponse(detail))
    }

    /**
     * 查询指定工作流的历史运行列表（按开始时间倒序）。
     *
     * @param id 工作流唯一标识
     * @return 运行摘要列表，工作流不存在时返回 404
     */
    @Operation(summary = "查询工作流运行列表", description = "需要管理员 Bearer 令牌鉴权；按开始时间倒序返回指定工作流的运行记录。")
    @GetMapping("/{id}/runs")
    fun listWorkflowRuns(
        @Parameter(description = "工作流唯一标识")
        @PathVariable id: String,
    ): ApiResponse<List<WorkflowRunSummaryResponse>> {
        if (workflowMapper.findById(id) == null) {
            return responseFactory.error(WorkflowErrorCode.WORKFLOW_NOT_FOUND)
        }
        return responseFactory.ok(
            workflowRunMapper.listRunsByWorkflowId(id).map {
                WorkflowRunSummaryResponse(
                    runId = it.runId,
                    workflowId = it.workflowId,
                    status = it.status,
                    error = it.error,
                    startedAt = it.startedAt,
                    finishedAt = it.finishedAt,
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
            if (!isValidTriggerNode(node)) {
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
     * 校验触发器节点类型与配置参数：当前仅允许 `trigger.manual` 与 `trigger.schedule`。
     *
     * @param node 画布节点定义
     * @return 非触发器节点或触发器校验通过返回 `true`
     */
    private fun isValidTriggerNode(node: WorkflowNode): Boolean {
        if (!node.type.startsWith("trigger.")) {
            return true
        }
        if (!WorkflowNodeTypes.TRIGGER_TYPES.contains(node.type)) {
            return false
        }
        if (node.type == WorkflowNodeTypes.TRIGGER_SCHEDULE) {
            val cron = (node.config["cron"] as? String)?.trim().orEmpty()
            if (cron.isEmpty() || !CronExpression.isValidExpression(cron)) {
                return false
            }
            val rawTimezone = node.config["timezone"]
            if (rawTimezone != null) {
                val timezone = (rawTimezone as? String)?.trim().orEmpty()
                if (timezone.isEmpty() || runCatching { ZoneId.of(timezone) }.isFailure) {
                    return false
                }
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
            nodes = nodes,
            edges = edges,
            createdAt = record.createdAt,
            updatedAt = record.updatedAt,
        )
    }

    private fun toRunDetailResponse(detail: WorkflowRunDetail): WorkflowRunDetailResponse =
        WorkflowRunDetailResponse(
            runId = detail.run.runId,
            workflowId = detail.run.workflowId,
            status = detail.run.status,
            error = detail.run.error,
            startedAt = detail.run.startedAt,
            finishedAt = detail.run.finishedAt,
            nodes =
                detail.nodeRuns.map { nodeRun ->
                    val output = nodeRun.outputJson?.let { objectMapper.readValue(it, OUTPUT_MAP_TYPE) }
                    WorkflowNodeRunResponse(
                        nodeId = nodeRun.nodeId,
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

    companion object {
        private val NODE_LIST_TYPE = object : TypeReference<List<WorkflowNode>>() {}
        private val EDGE_LIST_TYPE = object : TypeReference<List<WorkflowEdge>>() {}
        private val OUTPUT_MAP_TYPE = object : TypeReference<Map<String, Any?>>() {}
    }
}
