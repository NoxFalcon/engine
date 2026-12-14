package com.mewrix.noxfalcon.engine.workflow

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.support.CronTrigger
import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.ZoneId
import java.util.concurrent.ScheduledFuture

/**
 * 工作流定时触发调度器，负责管理所有启用中的 `trigger.schedule` 节点。
 *
 * 在应用就绪后加载全量工作流，并在工作流增删改时动态同步其 Cron 调度任务。
 */
@Component
class WorkflowTriggerScheduler(
    private val workflowMapper: WorkflowMapper,
    private val workflowRunner: WorkflowRunner,
    private val taskScheduler: TaskScheduler,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val lock = Any()
    private val schedulesByWorkflow = HashMap<String, List<ScheduledFuture<*>>>()

    /**
     * 应用启动就绪后加载数据库中已保存的工作流并注册定时触发器。
     */
    @EventListener(ApplicationReadyEvent::class)
    fun loadAllSchedules() {
        val workflows = workflowMapper.listAll()
        synchronized(lock) {
            for (workflow in workflows) {
                syncWorkflowLocked(workflow)
            }
        }
    }

    /**
     * 按工作流 ID 重新同步其定时触发器（先取消旧任务，再注册当前有效任务）。
     *
     * @param workflowId 工作流唯一标识
     */
    fun syncWorkflow(workflowId: String) {
        val workflow = workflowMapper.findById(workflowId)
        synchronized(lock) {
            cancelWorkflowLocked(workflowId)
            if (workflow != null) {
                syncWorkflowLocked(workflow)
            }
        }
    }

    /**
     * 取消并移除指定工作流关联的全部定时触发任务。
     *
     * @param workflowId 工作流唯一标识
     */
    fun unscheduleWorkflow(workflowId: String) {
        synchronized(lock) {
            cancelWorkflowLocked(workflowId)
        }
    }

    /**
     * 容器关闭时清理全部活跃的定时任务。
     */
    @PreDestroy
    fun shutdown() {
        synchronized(lock) {
            for (futures in schedulesByWorkflow.values) {
                futures.forEach { it.cancel(false) }
            }
            schedulesByWorkflow.clear()
        }
    }

    private fun syncWorkflowLocked(workflow: WorkflowRecord) {
        cancelWorkflowLocked(workflow.id)
        val nodes = objectMapper.readValue(workflow.nodesJson, NODE_LIST_TYPE)
        val registered = ArrayList<ScheduledFuture<*>>()

        for (node in nodes) {
            if (node.disabled || node.type != WorkflowNodeTypes.TRIGGER_SCHEDULE) {
                continue
            }
            val trigger = buildCronTrigger(node) ?: continue
            val future =
                taskScheduler.schedule(
                    { triggerScheduledRun(workflow.id, node.id) },
                    trigger,
                )
            if (future != null) {
                registered.add(future)
            }
        }

        if (registered.isNotEmpty()) {
            schedulesByWorkflow[workflow.id] = registered
        }
    }

    private fun cancelWorkflowLocked(workflowId: String) {
        schedulesByWorkflow.remove(workflowId)?.forEach { it.cancel(false) }
    }

    private fun buildCronTrigger(node: WorkflowNode): CronTrigger? {
        val cron = (node.config["cron"] as? String)?.trim().orEmpty()
        if (cron.isEmpty()) {
            return null
        }
        val timezone = (node.config["timezone"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return runCatching {
            if (timezone != null) {
                CronTrigger(cron, ZoneId.of(timezone))
            } else {
                CronTrigger(cron)
            }
        }.onFailure { ex ->
            log.warn("Invalid schedule trigger config: nodeId={}, error={}", node.id, ex.message)
        }.getOrNull()
    }

    private fun triggerScheduledRun(
        workflowId: String,
        nodeId: String,
    ) {
        try {
            workflowRunner.startRun(workflowId)
        } catch (ex: Exception) {
            log.warn(
                "Scheduled workflow trigger failed: workflowId={}, nodeId={}, error={}",
                workflowId,
                nodeId,
                ex.message,
            )
        }
    }

    companion object {
        private val NODE_LIST_TYPE = object : TypeReference<List<WorkflowNode>>() {}
    }
}
