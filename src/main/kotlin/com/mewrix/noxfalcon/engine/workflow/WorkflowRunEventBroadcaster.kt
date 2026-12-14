package com.mewrix.noxfalcon.engine.workflow

import org.springframework.context.event.EventListener
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import tools.jackson.databind.ObjectMapper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 工作流执行实时事件类型。
 */
enum class WorkflowRunEventType(
    val eventName: String,
) {
    /** 运行实例已创建并启动。 */
    RUN_STARTED("run.started"),

    /** 单个节点状态或输出发生变更。 */
    NODE_UPDATED("node.updated"),

    /** 节点执行过程中的增量标准输出/错误日志块。 */
    NODE_OUTPUT("node.output"),

    /** 运行实例已收敛至终态（SUCCEEDED 或 FAILED）。 */
    RUN_COMPLETED("run.completed"),
}

/**
 * 工作流实时执行事件载荷，供 `WorkflowRunner` 发布并经 SSE 推送给前端。
 *
 * @property type 事件类型
 * @property workflowId 所属工作流 ID
 * @property runId 运行实例 ID
 * @property status 当前运行或节点状态
 * @property nodeId 节点 ID（仅 `NODE_UPDATED` 有值）
 * @property nodeType 节点类型（仅 `NODE_UPDATED` 有值）
 * @property taskId 关联设备任务 ID（可选）
 * @property output 节点输出对象（可选）
 * @property error 错误信息（可选）
 * @property startedAt 开始时间（Unix 秒，可选）
 * @property finishedAt 结束时间（Unix 秒，可选）
 */
data class WorkflowRunEvent(
    val type: WorkflowRunEventType,
    val workflowId: String,
    val runId: String,
    val status: String,
    val nodeId: String? = null,
    val nodeType: String? = null,
    val taskId: String? = null,
    val output: Map<String, Any?>? = null,
    val stream: String? = null,
    val chunk: String? = null,
    val seq: Long? = null,
    val error: String? = null,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
)

/**
 * 工作流 SSE 订阅管理与事件广播器。
 */
@Component
class WorkflowRunEventBroadcaster(
    private val objectMapper: ObjectMapper,
) {
    private class Subscription(
        val runIdFilter: String?,
        val emitter: SseEmitter,
    )

    private val subscriptionsByWorkflow = ConcurrentHashMap<String, CopyOnWriteArrayList<Subscription>>()

    /**
     * 为指定工作流（及可选单次运行 ID）创建 SSE 订阅流。
     *
     * @param workflowId 工作流唯一标识
     * @param runId 可选运行实例过滤 ID
     * @return 已发送初始握手事件的 [SseEmitter]
     */
    fun subscribe(
        workflowId: String,
        runId: String? = null,
    ): SseEmitter {
        val emitter = SseEmitter(DEFAULT_TIMEOUT_MS)
        val subscription = Subscription(runIdFilter = runId, emitter = emitter)
        val list = subscriptionsByWorkflow.computeIfAbsent(workflowId) { CopyOnWriteArrayList() }
        list.add(subscription)

        val cleanup = { removeSubscription(workflowId, subscription) }
        emitter.onCompletion(cleanup)
        emitter.onTimeout(cleanup)
        emitter.onError { cleanup() }

        runCatching {
            val payload = objectMapper.writeValueAsString(mapOf("workflowId" to workflowId, "runId" to runId))
            emitter.send(SseEmitter.event().name("connected").data(payload, MediaType.APPLICATION_JSON))
        }.onFailure {
            cleanup()
        }
        return emitter
    }

    /**
     * 监听工作流运行生命周期事件并推送给匹配的 SSE 订阅者。
     *
     * @param event 工作流执行事件
     */
    @EventListener
    fun onWorkflowRunEvent(event: WorkflowRunEvent) {
        val list = subscriptionsByWorkflow[event.workflowId] ?: return
        if (list.isEmpty()) {
            return
        }
        val json = objectMapper.writeValueAsString(event)
        for (subscription in list) {
            if (subscription.runIdFilter != null && subscription.runIdFilter != event.runId) {
                continue
            }
            try {
                subscription.emitter.send(
                    SseEmitter
                        .event()
                        .name(event.type.eventName)
                        .data(json, MediaType.APPLICATION_JSON),
                )
            } catch (_: Exception) {
                removeSubscription(event.workflowId, subscription)
            }
        }
    }

    private fun removeSubscription(
        workflowId: String,
        subscription: Subscription,
    ) {
        val list = subscriptionsByWorkflow[workflowId] ?: return
        list.remove(subscription)
        if (list.isEmpty()) {
            subscriptionsByWorkflow.remove(workflowId, list)
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 300_000L
    }
}
