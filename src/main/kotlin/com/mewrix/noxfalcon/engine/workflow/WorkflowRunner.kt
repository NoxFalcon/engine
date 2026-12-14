package com.mewrix.noxfalcon.engine.workflow

import com.mewrix.noxfalcon.engine.device.DeviceTaskCompletedEvent
import com.mewrix.noxfalcon.engine.device.DeviceTaskDispatcher
import com.mewrix.noxfalcon.engine.device.DeviceTaskOutputChunkEvent
import com.mewrix.noxfalcon.engine.device.DeviceTaskStatus
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 工作流启动失败异常，携带语义化 [WorkflowErrorCode] 供控制器返回统一错误响应。
 *
 * @property errorCode 工作流模块错误码
 */
class WorkflowRunException(
    val errorCode: WorkflowErrorCode,
) : RuntimeException(errorCode.code)

/**
 * 节点式工作流 DAG 编排执行引擎，负责拓扑校验、节点推进及设备任务回执联动。
 */
@Component
class WorkflowRunner(
    private val workflowMapper: WorkflowMapper,
    private val workflowRunMapper: WorkflowRunMapper,
    private val deviceTaskDispatcher: DeviceTaskDispatcher,
    private val objectMapper: ObjectMapper,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val runLocks = ConcurrentHashMap<String, ReentrantLock>()

    /**
     * 服务启动就绪时收敛遗留的未结束工作流运行与节点记录，防止因异常退出导致运行永久悬挂。
     *
     * @return 被收敛为 `FAILED` 的工作流运行实例数量
     */
    @EventListener(ApplicationReadyEvent::class)
    fun recoverIncompleteRuns(): Int {
        val now = Instant.now().epochSecond
        val recoveredNodes =
            workflowRunMapper.failIncompleteNodeRuns(
                error = STARTUP_RECOVERY_ERROR,
                finishedAt = now,
            )
        val recoveredRuns =
            workflowRunMapper.failIncompleteRuns(
                error = STARTUP_RECOVERY_ERROR,
                finishedAt = now,
            )
        if (recoveredRuns > 0 || recoveredNodes > 0) {
            log.warn(
                "Recovered {} incomplete workflow run(s) and {} node run(s) on startup",
                recoveredRuns,
                recoveredNodes,
            )
        }
        return recoveredRuns
    }

    /**
     * 触发指定工作流运行，校验无环后创建运行实例并推进可执行节点。
     *
     * @param workflowId 工作流 ID
     * @param triggerNodeId 指定触发本次运行的触发器节点 ID（可选；为空时默认激活手动触发器或唯一触发器）
     * @param runName 单次运行名称（可选；为空时默认使用 `#<序号>`）
     * @return 运行实例及各节点当前状态
     */
    fun startRun(
        workflowId: String,
        triggerNodeId: String? = null,
        runName: String? = null,
    ): WorkflowRunDetail {
        val workflow =
            workflowMapper.findById(workflowId)
                ?: throw WorkflowRunException(WorkflowErrorCode.WORKFLOW_NOT_FOUND)

        val nodes = objectMapper.readValue(workflow.nodesJson, NODE_LIST_TYPE)
        val edges = objectMapper.readValue(workflow.edgesJson, EDGE_LIST_TYPE)
        if (nodes.isEmpty() || !hasValidTriggerRoots(nodes, edges)) {
            throw WorkflowRunException(WorkflowErrorCode.INVALID_WORKFLOW_REQUEST)
        }
        if (triggerNodeId != null) {
            val matched = nodes.firstOrNull { it.id == triggerNodeId }
            if (matched == null || !WorkflowNodeTypes.isTrigger(matched.type) || matched.disabled) {
                throw WorkflowRunException(WorkflowErrorCode.INVALID_WORKFLOW_REQUEST)
            }
        }
        if (hasCycle(nodes, edges)) {
            throw WorkflowRunException(WorkflowErrorCode.WORKFLOW_CYCLE_DETECTED)
        }
        val activeTriggerIds = resolveActiveTriggerIds(nodes, triggerNodeId)
        if (activeTriggerIds.isEmpty()) {
            throw WorkflowRunException(WorkflowErrorCode.INVALID_WORKFLOW_REQUEST)
        }

        val runId = UUID.randomUUID().toString()
        val now = Instant.now().epochSecond
        val workflowLock = runLocks.computeIfAbsent("seq:$workflowId") { ReentrantLock() }
        workflowLock.lock()
        try {
            val runNumber = workflowRunMapper.nextRunNumber(workflowId)
            val resolvedRunName = runName?.trim()?.takeIf { it.isNotEmpty() } ?: "#$runNumber"
            workflowRunMapper.insertRun(
                runId = runId,
                workflowId = workflowId,
                runNumber = runNumber,
                runName = resolvedRunName,
                status = WorkflowRunStatus.RUNNING.name,
                startedAt = now,
            )
        } finally {
            workflowLock.unlock()
        }
        eventPublisher.publishEvent(
            WorkflowRunEvent(
                type = WorkflowRunEventType.RUN_STARTED,
                workflowId = workflowId,
                runId = runId,
                status = WorkflowRunStatus.RUNNING.name,
                startedAt = now,
            ),
        )
        for ((id, type) in nodes) {
            val initialStatus =
                if (WorkflowNodeTypes.isTrigger(type) && !activeTriggerIds.contains(id)) {
                    WorkflowNodeStatus.SKIPPED.name
                } else {
                    WorkflowNodeStatus.PENDING.name
                }
            workflowRunMapper.insertNodeRun(
                runId = runId,
                nodeId = id,
                nodeType = type,
                status = initialStatus,
            )
            if (initialStatus == WorkflowNodeStatus.SKIPPED.name) {
                publishNodeEvent(
                    workflowId = workflowId,
                    runId = runId,
                    nodeId = id,
                    nodeType = type,
                    status = initialStatus,
                )
            }
        }

        advanceRun(runId, nodes, edges)
        return requireNotNull(getRunDetail(workflowId, runId))
    }

    /**
     * 查询指定工作流下的运行实例详情。
     *
     * @param workflowId 工作流 ID
     * @param runId 运行实例 ID
     * @return 运行实例详情，不存在或归属不匹配时返回 `null`
     */
    fun getRunDetail(
        workflowId: String,
        runId: String,
    ): WorkflowRunDetail? {
        val run = workflowRunMapper.findRunById(runId) ?: return null
        if (run.workflowId != workflowId) {
            return null
        }
        val nodeRuns = workflowRunMapper.listNodeRuns(runId)
        return WorkflowRunDetail(run = run, nodeRuns = nodeRuns)
    }

    /**
     * 取消正在运行的工作流实例，向活跃设备任务下发取消指令并将未完成节点收敛为终态。
     *
     * @param workflowId 工作流 ID
     * @param runId 运行实例 ID
     * @return 更新后的运行详情，不存在或归属不匹配时返回 `null`
     */
    fun cancelRun(
        workflowId: String,
        runId: String,
    ): WorkflowRunDetail? {
        val lock = runLocks.computeIfAbsent(runId) { ReentrantLock() }
        lock.withLock {
            val run = workflowRunMapper.findRunById(runId) ?: return null
            if (run.workflowId != workflowId) {
                return null
            }
            if (run.finishedAt != null) {
                return WorkflowRunDetail(run = run, nodeRuns = workflowRunMapper.listNodeRuns(runId))
            }

            val now = Instant.now().epochSecond
            val cancelError = "Cancelled by user"
            val nodeRuns = workflowRunMapper.listNodeRuns(runId)
            for (nodeRun in nodeRuns) {
                when (nodeRun.status) {
                    WorkflowNodeStatus.RUNNING.name -> {
                        if (!nodeRun.taskId.isNullOrBlank()) {
                            deviceTaskDispatcher.cancelTask(nodeRun.taskId)
                        }
                        workflowRunMapper.completeNodeRun(
                            runId = runId,
                            nodeId = nodeRun.nodeId,
                            status = WorkflowNodeStatus.CANCELLED.name,
                            outputJson = nodeRun.outputJson,
                            error = cancelError,
                            startedAt = nodeRun.startedAt ?: now,
                            finishedAt = now,
                        )
                        publishNodeEvent(
                            workflowId = workflowId,
                            runId = runId,
                            nodeId = nodeRun.nodeId,
                            nodeType = nodeRun.nodeType,
                            taskId = nodeRun.taskId,
                            status = WorkflowNodeStatus.CANCELLED.name,
                            error = cancelError,
                            startedAt = nodeRun.startedAt ?: now,
                            finishedAt = now,
                        )
                    }

                    WorkflowNodeStatus.PENDING.name -> {
                        workflowRunMapper.completeNodeRun(
                            runId = runId,
                            nodeId = nodeRun.nodeId,
                            status = WorkflowNodeStatus.SKIPPED.name,
                            outputJson = null,
                            error = null,
                            startedAt = now,
                            finishedAt = now,
                        )
                        publishNodeEvent(
                            workflowId = workflowId,
                            runId = runId,
                            nodeId = nodeRun.nodeId,
                            nodeType = nodeRun.nodeType,
                            status = WorkflowNodeStatus.SKIPPED.name,
                            startedAt = now,
                            finishedAt = now,
                        )
                    }
                }
            }

            workflowRunMapper.completeRun(
                runId = runId,
                status = WorkflowRunStatus.CANCELLED.name,
                error = cancelError,
                finishedAt = now,
            )
            eventPublisher.publishEvent(
                WorkflowRunEvent(
                    type = WorkflowRunEventType.RUN_COMPLETED,
                    workflowId = workflowId,
                    runId = runId,
                    status = WorkflowRunStatus.CANCELLED.name,
                    error = cancelError,
                    finishedAt = now,
                ),
            )
            runLocks.remove(runId)
            return requireNotNull(getRunDetail(workflowId, runId))
        }
    }

    /**
     * 监听设备任务增量输出块事件，映射为工作流节点增量日志事件并实时推送。
     *
     * @param event 设备任务增量输出事件
     */
    @EventListener
    fun onDeviceTaskOutputChunk(event: DeviceTaskOutputChunkEvent) {
        val nodeRun = workflowRunMapper.findNodeRunByTaskId(event.taskId) ?: return
        val run = workflowRunMapper.findRunById(nodeRun.runId) ?: return
        eventPublisher.publishEvent(
            WorkflowRunEvent(
                type = WorkflowRunEventType.NODE_OUTPUT,
                workflowId = run.workflowId,
                runId = run.runId,
                status = nodeRun.status,
                nodeId = nodeRun.nodeId,
                nodeType = nodeRun.nodeType,
                taskId = event.taskId,
                stream = event.stream,
                chunk = event.data,
                seq = event.seq,
            ),
        )
    }

    /**
     * 监听设备任务完成事件，回写对应节点结果并继续推进下游 DAG 节点。
     *
     * @param event 设备任务完成事件
     */
    @EventListener
    fun onDeviceTaskCompleted(event: DeviceTaskCompletedEvent) {
        val task = event.task
        val nodeRun = workflowRunMapper.findNodeRunByTaskId(task.taskId) ?: return
        val run = workflowRunMapper.findRunById(nodeRun.runId) ?: return
        val workflow = workflowMapper.findById(run.workflowId) ?: return

        val nodes = objectMapper.readValue(workflow.nodesJson, NODE_LIST_TYPE)
        val edges = objectMapper.readValue(workflow.edgesJson, EDGE_LIST_TYPE)

        val lock = runLocks.computeIfAbsent(run.runId) { ReentrantLock() }
        lock.withLock {
            val latestRun = workflowRunMapper.findRunById(run.runId) ?: return
            if (latestRun.finishedAt != null) {
                return
            }
            val status =
                if (task.status == DeviceTaskStatus.SUCCEEDED.name) {
                    WorkflowNodeStatus.SUCCEEDED.name
                } else {
                    WorkflowNodeStatus.FAILED.name
                }
            val output =
                mapOf(
                    "exitCode" to task.exitCode,
                    "stdout" to (task.stdout ?: ""),
                    "stderr" to (task.stderr ?: ""),
                )
            val outputJson = objectMapper.writeValueAsString(output)
            val finishedAt = task.finishedAt ?: Instant.now().epochSecond
            val startedAt = nodeRun.startedAt ?: finishedAt
            workflowRunMapper.completeNodeRun(
                runId = run.runId,
                nodeId = nodeRun.nodeId,
                status = status,
                outputJson = outputJson,
                error = task.error,
                startedAt = startedAt,
                finishedAt = finishedAt,
            )
            publishNodeEvent(
                workflowId = run.workflowId,
                runId = run.runId,
                nodeId = nodeRun.nodeId,
                nodeType = nodeRun.nodeType,
                taskId = nodeRun.taskId,
                status = status,
                output = output,
                error = task.error,
                startedAt = startedAt,
                finishedAt = finishedAt,
            )
            advanceRunLocked(run.runId, nodes, edges)
        }
    }

    /**
     * 在持有运行实例锁的前提下推进所有已就绪的下游节点。
     *
     * @param runId 运行实例 ID
     * @param nodes 工作流节点列表
     * @param edges 工作流有向边列表
     */
    private fun advanceRun(
        runId: String,
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
    ) {
        val lock = runLocks.computeIfAbsent(runId) { ReentrantLock() }
        lock.withLock {
            advanceRunLocked(runId, nodes, edges)
        }
    }

    /**
     * 执行单次拓扑就绪扫描，派发就绪节点并在全部终态时收敛运行实例状态。
     *
     * @param runId 运行实例 ID
     * @param nodes 工作流节点列表
     * @param edges 工作流有向边列表
     */
    private fun advanceRunLocked(
        runId: String,
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
    ) {
        val run = workflowRunMapper.findRunById(runId) ?: return
        if (run.finishedAt != null) {
            runLocks.remove(runId)
            return
        }

        val incomingByTarget = edges.groupBy { it.target }

        while (true) {
            val currentNodeRuns = workflowRunMapper.listNodeRuns(runId)
            val nodeRunsById = currentNodeRuns.associateBy { it.nodeId }
            val statusByNodeId = currentNodeRuns.associate { it.nodeId to it.status }
            if (statusByNodeId.values.any { it == WorkflowNodeStatus.FAILED.name }) {
                break
            }

            var progressed = false
            for (node in nodes) {
                if (statusByNodeId[node.id] != WorkflowNodeStatus.PENDING.name) {
                    continue
                }
                val incomingEdges = incomingByTarget[node.id].orEmpty()
                val upstreamReady =
                    incomingEdges.all { edge ->
                        val upstreamStatus = statusByNodeId[edge.source]
                        upstreamStatus == WorkflowNodeStatus.SUCCEEDED.name ||
                            upstreamStatus == WorkflowNodeStatus.SKIPPED.name
                    }
                if (!upstreamReady) {
                    continue
                }

                // 若非触发器节点的所有前置连线均被跳过（含未激活触发器或未命中的条件分支），则当前节点也跳过
                if (incomingEdges.isNotEmpty() &&
                    incomingEdges.all { isEdgeSkipped(it, statusByNodeId, nodeRunsById) }
                ) {
                    val now = Instant.now().epochSecond
                    workflowRunMapper.completeNodeRun(
                        runId = runId,
                        nodeId = node.id,
                        status = WorkflowNodeStatus.SKIPPED.name,
                        outputJson = null,
                        error = null,
                        startedAt = now,
                        finishedAt = now,
                    )
                    publishNodeEvent(
                        workflowId = run.workflowId,
                        runId = runId,
                        nodeId = node.id,
                        nodeType = node.type,
                        status = WorkflowNodeStatus.SKIPPED.name,
                        startedAt = now,
                        finishedAt = now,
                    )
                    progressed = true
                    continue
                }

                if (executeReadyNode(run.workflowId, runId, node, incomingEdges, nodeRunsById)) {
                    progressed = true
                }
            }

            if (!progressed) {
                break
            }
        }

        val finalNodeRuns = workflowRunMapper.listNodeRuns(runId)
        val failedNode = finalNodeRuns.firstOrNull { it.status == WorkflowNodeStatus.FAILED.name }
        val hasActive =
            finalNodeRuns.any {
                it.status == WorkflowNodeStatus.RUNNING.name
            }
        if (failedNode != null && !hasActive) {
            val finishedAt = Instant.now().epochSecond
            val error = failedNode.error ?: "Node ${failedNode.nodeId} failed"
            workflowRunMapper.completeRun(
                runId = runId,
                status = WorkflowRunStatus.FAILED.name,
                error = error,
                finishedAt = finishedAt,
            )
            eventPublisher.publishEvent(
                WorkflowRunEvent(
                    type = WorkflowRunEventType.RUN_COMPLETED,
                    workflowId = run.workflowId,
                    runId = runId,
                    status = WorkflowRunStatus.FAILED.name,
                    error = error,
                    finishedAt = finishedAt,
                ),
            )
            runLocks.remove(runId)
        } else if (finalNodeRuns.all {
                it.status == WorkflowNodeStatus.SUCCEEDED.name || it.status == WorkflowNodeStatus.SKIPPED.name
            }
        ) {
            val finishedAt = Instant.now().epochSecond
            workflowRunMapper.completeRun(
                runId = runId,
                status = WorkflowRunStatus.SUCCEEDED.name,
                error = null,
                finishedAt = finishedAt,
            )
            eventPublisher.publishEvent(
                WorkflowRunEvent(
                    type = WorkflowRunEventType.RUN_COMPLETED,
                    workflowId = run.workflowId,
                    runId = runId,
                    status = WorkflowRunStatus.SUCCEEDED.name,
                    finishedAt = finishedAt,
                ),
            )
            runLocks.remove(runId)
        }
    }

    /**
     * 执行单个就绪节点，返回是否同步推进了终态（触发下一轮扫描）。
     *
     * @param workflowId 所属工作流 ID
     * @param runId 运行实例 ID
     * @param node 就绪节点定义
     * @return 若节点同步结束（如触发器或禁用节点）返回 `true`，异步等待回执或失败返回 `false`
     */
    private fun executeReadyNode(
        workflowId: String,
        runId: String,
        node: WorkflowNode,
        incomingEdges: List<WorkflowEdge>,
        nodeRunsById: Map<String, WorkflowNodeRunRecord>,
    ): Boolean {
        val now = Instant.now().epochSecond
        if (node.disabled) {
            workflowRunMapper.completeNodeRun(
                runId = runId,
                nodeId = node.id,
                status = WorkflowNodeStatus.SKIPPED.name,
                outputJson = null,
                error = null,
                startedAt = now,
                finishedAt = now,
            )
            publishNodeEvent(
                workflowId = workflowId,
                runId = runId,
                nodeId = node.id,
                nodeType = node.type,
                status = WorkflowNodeStatus.SKIPPED.name,
                startedAt = now,
                finishedAt = now,
            )
            return true
        }

        return when (node.type) {
            WorkflowNodeTypes.TRIGGER_MANUAL,
            WorkflowNodeTypes.TRIGGER_SCHEDULE,
            -> {
                workflowRunMapper.completeNodeRun(
                    runId = runId,
                    nodeId = node.id,
                    status = WorkflowNodeStatus.SUCCEEDED.name,
                    outputJson = null,
                    error = null,
                    startedAt = now,
                    finishedAt = now,
                )
                publishNodeEvent(
                    workflowId = workflowId,
                    runId = runId,
                    nodeId = node.id,
                    nodeType = node.type,
                    status = WorkflowNodeStatus.SUCCEEDED.name,
                    startedAt = now,
                    finishedAt = now,
                )
                true
            }

            WorkflowNodeTypes.DEVICE_SHELL -> {
                dispatchShellNode(workflowId, runId, node, incomingEdges, nodeRunsById, now)
                false
            }

            WorkflowNodeTypes.LOGIC_IF -> {
                executeIfNode(workflowId, runId, node, incomingEdges, nodeRunsById, now)
                true
            }

            else -> {
                val error = "Unsupported node type: ${node.type}"
                workflowRunMapper.completeNodeRun(
                    runId = runId,
                    nodeId = node.id,
                    status = WorkflowNodeStatus.FAILED.name,
                    outputJson = null,
                    error = error,
                    startedAt = now,
                    finishedAt = now,
                )
                publishNodeEvent(
                    workflowId = workflowId,
                    runId = runId,
                    nodeId = node.id,
                    nodeType = node.type,
                    status = WorkflowNodeStatus.FAILED.name,
                    error = error,
                    startedAt = now,
                    finishedAt = now,
                )
                false
            }
        }
    }

    /**
     * 解析 `device.shell` 节点配置并通过 [DeviceTaskDispatcher] 下发给在线设备。
     *
     * @param workflowId 所属工作流 ID
     * @param runId 运行实例 ID
     * @param node `device.shell` 节点定义
     * @param now 当前时间（Unix 秒）
     */
    private fun dispatchShellNode(
        workflowId: String,
        runId: String,
        node: WorkflowNode,
        incomingEdges: List<WorkflowEdge>,
        nodeRunsById: Map<String, WorkflowNodeRunRecord>,
        now: Long,
    ) {
        val rawDeviceId = (node.config["deviceId"] as? String)?.trim().orEmpty()
        val rawScript = (node.config["script"] as? String).orEmpty()
        val deviceId = resolveNodeExpressions(rawDeviceId, incomingEdges, nodeRunsById).trim()
        val script = resolveNodeExpressions(rawScript, incomingEdges, nodeRunsById)
        val timeoutSeconds =
            (node.config["timeoutSeconds"] as? Number)?.toInt() ?: DeviceTaskDispatcher.DEFAULT_TIMEOUT_SECONDS

        try {
            require(deviceId.isNotEmpty()) { "deviceId is required for device.shell node" }
            val task = deviceTaskDispatcher.dispatchShell(deviceId, script, timeoutSeconds)
            workflowRunMapper.markNodeRunning(
                runId = runId,
                nodeId = node.id,
                taskId = task.taskId,
                startedAt = now,
            )
            publishNodeEvent(
                workflowId = workflowId,
                runId = runId,
                nodeId = node.id,
                nodeType = node.type,
                taskId = task.taskId,
                status = WorkflowNodeStatus.RUNNING.name,
                startedAt = now,
            )
        } catch (ex: Exception) {
            log.warn("Failed to dispatch node={} in workflow run={}", node.id, runId, ex)
            val error = ex.message ?: "Failed to dispatch node"
            workflowRunMapper.completeNodeRun(
                runId = runId,
                nodeId = node.id,
                status = WorkflowNodeStatus.FAILED.name,
                outputJson = null,
                error = error,
                startedAt = now,
                finishedAt = now,
            )
            publishNodeEvent(
                workflowId = workflowId,
                runId = runId,
                nodeId = node.id,
                nodeType = node.type,
                status = WorkflowNodeStatus.FAILED.name,
                error = error,
                startedAt = now,
                finishedAt = now,
            )
        }
    }

    /**
     * 计算 `logic.if` 条件分支节点并回写命中的分支结果（`branch`: `"true"` / `"false"`）。
     *
     * @param workflowId 所属工作流 ID
     * @param runId 运行实例 ID
     * @param node `logic.if` 节点定义
     * @param incomingEdges 上游连线列表
     * @param nodeRunsById 当前运行各节点记录
     * @param now 当前时间（Unix 秒）
     */
    private fun executeIfNode(
        workflowId: String,
        runId: String,
        node: WorkflowNode,
        incomingEdges: List<WorkflowEdge>,
        nodeRunsById: Map<String, WorkflowNodeRunRecord>,
        now: Long,
    ) {
        val rawLeft = (node.config["left"] as? String)?.ifBlank { "{{ \$input.exitCode }}" } ?: "{{ \$input.exitCode }}"
        val operator = (node.config["operator"] as? String)?.trim()?.ifEmpty { "equals" } ?: "equals"
        val rawRight = (node.config["right"] as? String) ?: "0"

        val left = resolveNodeExpressions(rawLeft, incomingEdges, nodeRunsById)
        val right = resolveNodeExpressions(rawRight, incomingEdges, nodeRunsById)

        val matched =
            try {
                when (operator) {
                    "equals" -> {
                        left == right
                    }

                    "not_equals" -> {
                        left != right
                    }

                    "contains" -> {
                        left.contains(right)
                    }

                    "not_contains" -> {
                        !left.contains(right)
                    }

                    "regex" -> {
                        Regex(right).containsMatchIn(left)
                    }

                    "gt" -> {
                        val l = left.toDoubleOrNull()
                        val r = right.toDoubleOrNull()
                        l != null && r != null && l > r
                    }

                    "lt" -> {
                        val l = left.toDoubleOrNull()
                        val r = right.toDoubleOrNull()
                        l != null && r != null && l < r
                    }

                    else -> {
                        throw IllegalArgumentException("Unsupported if operator: $operator")
                    }
                }
            } catch (ex: Exception) {
                val error = ex.message ?: "Failed to evaluate condition"
                workflowRunMapper.completeNodeRun(
                    runId = runId,
                    nodeId = node.id,
                    status = WorkflowNodeStatus.FAILED.name,
                    outputJson = null,
                    error = error,
                    startedAt = now,
                    finishedAt = now,
                )
                publishNodeEvent(
                    workflowId = workflowId,
                    runId = runId,
                    nodeId = node.id,
                    nodeType = node.type,
                    status = WorkflowNodeStatus.FAILED.name,
                    error = error,
                    startedAt = now,
                    finishedAt = now,
                )
                return
            }

        val branch = if (matched) "true" else "false"
        val output =
            mapOf(
                "matched" to matched,
                "branch" to branch,
                "left" to left,
                "operator" to operator,
                "right" to right,
            )
        val outputJson = objectMapper.writeValueAsString(output)
        workflowRunMapper.completeNodeRun(
            runId = runId,
            nodeId = node.id,
            status = WorkflowNodeStatus.SUCCEEDED.name,
            outputJson = outputJson,
            error = null,
            startedAt = now,
            finishedAt = now,
        )
        publishNodeEvent(
            workflowId = workflowId,
            runId = runId,
            nodeId = node.id,
            nodeType = node.type,
            status = WorkflowNodeStatus.SUCCEEDED.name,
            output = output,
            startedAt = now,
            finishedAt = now,
        )
    }

    private fun isEdgeSkipped(
        edge: WorkflowEdge,
        statusByNodeId: Map<String, String>,
        nodeRunsById: Map<String, WorkflowNodeRunRecord>,
    ): Boolean {
        val sourceStatus = statusByNodeId[edge.source]
        if (sourceStatus == WorkflowNodeStatus.SKIPPED.name) {
            return true
        }
        if (sourceStatus != WorkflowNodeStatus.SUCCEEDED.name) {
            return false
        }
        val sourceRun = nodeRunsById[edge.source] ?: return false
        if (sourceRun.nodeType != WorkflowNodeTypes.LOGIC_IF) {
            return false
        }
        val handle = edge.sourceHandle?.trim()?.lowercase()
        if (handle != "true" && handle != "false") {
            return false
        }
        val json = sourceRun.outputJson ?: return false
        val branch =
            runCatching { objectMapper.readValue(json, OUTPUT_MAP_TYPE)["branch"] as? String }
                .getOrNull()
                ?.lowercase()
        return branch != null && handle != branch
    }

    /**
     * 解析脚本或参数模板中的上下文变量表达式，支持 `{{ $input.<field> }}` 与 `{{ $nodes.<nodeId>.<field> }}`。
     *
     * 为避免破坏单行 Shell 命令拼接，`stdout` 与 `stderr` 在模板替换时自动裁剪末尾换行符（`\r`/`\n`）；
     * 未命中的变量统一替换为空字符串。
     *
     * @param template 原始模板文本
     * @param incomingEdges 当前节点的上游连线列表
     * @param nodeRunsById 当前运行实例各节点记录映射
     * @return 替换完成后的文本
     */
    private fun resolveNodeExpressions(
        template: String,
        incomingEdges: List<WorkflowEdge>,
        nodeRunsById: Map<String, WorkflowNodeRunRecord>,
    ): String {
        if (!template.contains("{{")) {
            return template
        }
        val parsedOutputs = HashMap<String, Map<String, Any?>>()
        val defaultInputRun =
            incomingEdges
                .mapNotNull { nodeRunsById[it.source] }
                .firstOrNull { it.status == WorkflowNodeStatus.SUCCEEDED.name }
                ?: incomingEdges.mapNotNull { nodeRunsById[it.source] }.firstOrNull()

        return EXPRESSION_REGEX.replace(template) { match ->
            val expr = match.groupValues[1].trim()
            val value = resolveSingleExpression(expr, defaultInputRun, nodeRunsById, parsedOutputs)
            value ?: ""
        }
    }

    private fun resolveSingleExpression(
        expr: String,
        defaultInputRun: WorkflowNodeRunRecord?,
        nodeRunsById: Map<String, WorkflowNodeRunRecord>,
        parsedOutputs: MutableMap<String, Map<String, Any?>>,
    ): String? {
        if (expr.startsWith("\$input.")) {
            val field = expr.removePrefix("\$input.").trim()
            return readNodeField(defaultInputRun, field, parsedOutputs)
        }
        val bracketMatch = NODES_BRACKET_REGEX.matchEntire(expr)
        if (bracketMatch != null) {
            val nodeId = bracketMatch.groupValues[1]
            val field = bracketMatch.groupValues[2].trim()
            return readNodeField(nodeRunsById[nodeId], field, parsedOutputs)
        }
        val dotMatch = NODES_DOT_REGEX.matchEntire(expr)
        if (dotMatch != null) {
            val nodeId = dotMatch.groupValues[1]
            val field = dotMatch.groupValues[2].trim()
            return readNodeField(nodeRunsById[nodeId], field, parsedOutputs)
        }
        return null
    }

    private fun readNodeField(
        nodeRun: WorkflowNodeRunRecord?,
        field: String,
        parsedOutputs: MutableMap<String, Map<String, Any?>>,
    ): String? {
        if (nodeRun == null) {
            return null
        }
        if (field == "status") {
            return nodeRun.status
        }
        val outputMap =
            parsedOutputs.getOrPut(nodeRun.nodeId) {
                val json = nodeRun.outputJson
                if (json.isNullOrBlank()) {
                    emptyMap()
                } else {
                    runCatching { objectMapper.readValue(json, OUTPUT_MAP_TYPE) }.getOrDefault(emptyMap())
                }
            }
        val raw = outputMap[field] ?: return null
        val text = raw.toString()
        return if (field == "stdout" || field == "stderr") {
            text.trimEnd('\r', '\n')
        } else {
            text
        }
    }

    private fun publishNodeEvent(
        workflowId: String,
        runId: String,
        nodeId: String,
        nodeType: String,
        status: String,
        taskId: String? = null,
        output: Map<String, Any?>? = null,
        error: String? = null,
        startedAt: Long? = null,
        finishedAt: Long? = null,
    ) {
        eventPublisher.publishEvent(
            WorkflowRunEvent(
                type = WorkflowRunEventType.NODE_UPDATED,
                workflowId = workflowId,
                runId = runId,
                status = status,
                nodeId = nodeId,
                nodeType = nodeType,
                taskId = taskId,
                output = output,
                error = error,
                startedAt = startedAt,
                finishedAt = finishedAt,
            ),
        )
    }

    /**
     * 解析本次运行应当激活的触发器节点集合；未指定触发器时仅激活启用的手动触发器。
     *
     * @param nodes 节点列表
     * @param triggerNodeId 指定触发器节点 ID（可选）
     * @return 激活的触发器节点 ID 集合
     */
    private fun resolveActiveTriggerIds(
        nodes: List<WorkflowNode>,
        triggerNodeId: String?,
    ): Set<String> {
        if (triggerNodeId != null) {
            return setOf(triggerNodeId)
        }
        return nodes
            .filter { it.type == WorkflowNodeTypes.TRIGGER_MANUAL && !it.disabled }
            .mapTo(HashSet()) { it.id }
    }

    /**
     * 校验工作流至少包含一个触发器节点，触发器无上游入边，且所有非触发器节点均从触发器可达。
     *
     * @param nodes 节点列表
     * @param edges 有向边列表
     * @return 校验通过返回 `true`
     */
    private fun hasValidTriggerRoots(
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
    ): Boolean {
        val triggerIds = nodes.filter { WorkflowNodeTypes.isTrigger(it.type) }.mapTo(HashSet()) { it.id }
        if (triggerIds.isEmpty()) {
            return false
        }
        if (edges.any { triggerIds.contains(it.target) }) {
            return false
        }
        val targets = edges.mapTo(HashSet()) { it.target }
        return nodes.all { triggerIds.contains(it.id) || targets.contains(it.id) }
    }

    /**
     * 使用 Kahn 拓扑排序检测有向图是否存在环。
     *
     * @param nodes 节点列表
     * @param edges 有向边列表
     * @return 存在环返回 `true`
     */
    private fun hasCycle(
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
    ): Boolean {
        val inDegree = nodes.associate { it.id to 0 }.toMutableMap()
        val outgoing = HashMap<String, MutableList<String>>()
        for (edge in edges) {
            inDegree[edge.target] = (inDegree[edge.target] ?: 0) + 1
            outgoing.computeIfAbsent(edge.source) { ArrayList() }.add(edge.target)
        }

        val queue = ArrayDeque(inDegree.filterValues { it == 0 }.keys)
        var visited = 0
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            visited++
            for (next in outgoing[current].orEmpty()) {
                val updated = (inDegree[next] ?: 0) - 1
                inDegree[next] = updated
                if (updated == 0) {
                    queue.addLast(next)
                }
            }
        }
        return visited != nodes.size
    }

    companion object {
        private const val STARTUP_RECOVERY_ERROR = "Engine restarted before workflow run completed"
        private val EXPRESSION_REGEX = Regex("\\{\\{\\s*(.+?)\\s*}}")
        private val NODES_DOT_REGEX = Regex("^\\\$nodes\\.([A-Za-z0-9_-]+)\\.(.+)$")
        private val NODES_BRACKET_REGEX = Regex("^\\\$nodes\\[['\"]([^'\"]+)['\"]\\]\\.(.+)$")
        private val NODE_LIST_TYPE = object : TypeReference<List<WorkflowNode>>() {}
        private val EDGE_LIST_TYPE = object : TypeReference<List<WorkflowEdge>>() {}
        private val OUTPUT_MAP_TYPE = object : TypeReference<Map<String, Any?>>() {}
    }
}

/**
 * 工作流运行详情组合模型。
 *
 * @property run 运行实例主记录
 * @property nodeRuns 节点运行记录列表
 */
data class WorkflowRunDetail(
    val run: WorkflowRunRecord,
    val nodeRuns: List<WorkflowNodeRunRecord>,
)
