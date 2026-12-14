package com.mewrix.noxfalcon.engine.workflow

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.scheduling.support.CronExpression
import org.springframework.scheduling.support.CronTrigger
import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.ZoneId
import java.util.concurrent.ScheduledFuture

/**
 * 工作流节点分类：将触发器节点与普通执行节点明确区分为独立类别。
 */
enum class WorkflowNodeKind {
    /** 触发器节点（工作流入口，仅支持手动与定时触发）。 */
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
    const val LOGIC_IF = "logic.if"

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
 * 已注册触发器的运行时句柄，用于取消或释放底层调度资源。
 */
class TriggerRegistration(
    private val onCancel: () -> Unit,
) {
    /** 取消当前触发器注册。 */
    fun cancel() {
        onCancel()
    }
}

/**
 * 工作流触发器处理器抽象基类（使用抽象类而非接口，避免被 MyBatis `@MapperScan` 误扫描）。
 */
abstract class WorkflowTriggerHandler {
    /** 处理器负责的触发器节点类型标识。 */
    abstract val type: String

    /**
     * 校验触发器节点配置是否合法。
     *
     * @param node 画布节点定义
     * @return 合法返回 `true`
     */
    abstract fun validate(node: WorkflowNode): Boolean

    /**
     * 为指定工作流节点注册运行时触发机制（如无需后台调度则返回 `null`）。
     *
     * @param workflowId 工作流 ID
     * @param node 触发器节点定义
     * @param fire 触发回调函数（传入触发器节点 ID）
     * @return 注册句柄；纯被动触发器（如手动触发）返回 `null`
     */
    abstract fun register(
        workflowId: String,
        node: WorkflowNode,
        fire: (String) -> Unit,
    ): TriggerRegistration?
}

/**
 * 手动触发器处理器（`trigger.manual`）。
 */
@Component
class ManualTriggerHandler : WorkflowTriggerHandler() {
    override val type: String = WorkflowNodeTypes.TRIGGER_MANUAL

    override fun validate(node: WorkflowNode): Boolean = true

    override fun register(
        workflowId: String,
        node: WorkflowNode,
        fire: (String) -> Unit,
    ): TriggerRegistration? = null
}

/**
 * 定时触发器处理器（`trigger.schedule`），使用独立线程池调度 Cron 任务。
 */
@Component
class ScheduleTriggerHandler : WorkflowTriggerHandler() {
    private val log = LoggerFactory.getLogger(javaClass)
    private val taskScheduler: ThreadPoolTaskScheduler =
        ThreadPoolTaskScheduler().apply {
            poolSize = SCHEDULE_POOL_SIZE
            setThreadNamePrefix("workflow-trigger-")
            setWaitForTasksToCompleteOnShutdown(false)
            initialize()
        }

    override val type: String = WorkflowNodeTypes.TRIGGER_SCHEDULE

    override fun validate(node: WorkflowNode): Boolean {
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
        return true
    }

    override fun register(
        workflowId: String,
        node: WorkflowNode,
        fire: (String) -> Unit,
    ): TriggerRegistration? {
        val trigger = buildCronTrigger(node) ?: return null
        val future: ScheduledFuture<*> =
            taskScheduler.schedule(
                { fire(node.id) },
                trigger,
            ) ?: return null
        return TriggerRegistration { future.cancel(false) }
    }

    /**
     * 容器关闭时销毁定时触发专用线程池。
     */
    @PreDestroy
    fun destroy() {
        taskScheduler.shutdown()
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

    companion object {
        private const val SCHEDULE_POOL_SIZE = 4
    }
}

/**
 * 工作流内部触发器调度引擎，统一管理触发器处理器注册、配置校验、生命周期同步与运行拉起。
 */
@Component
class WorkflowTriggerEngine(
    private val workflowMapper: WorkflowMapper,
    private val workflowRunner: WorkflowRunner,
    handlers: List<WorkflowTriggerHandler>,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val handlerByType: Map<String, WorkflowTriggerHandler> = handlers.associateBy { it.type }
    private val lock = Any()
    private val registrationsByWorkflow = HashMap<String, List<TriggerRegistration>>()

    /**
     * 校验触发器节点类型及配置参数（仅允许已注册的触发器类型）。
     *
     * @param node 画布节点定义
     * @return 校验通过返回 `true`
     */
    fun validateTriggerNode(node: WorkflowNode): Boolean {
        val handler = handlerByType[node.type] ?: return false
        return handler.validate(node)
    }

    /**
     * 应用启动就绪后加载数据库中已保存的工作流并注册活跃触发器。
     */
    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        val workflows = workflowMapper.listAll()
        synchronized(lock) {
            for (workflow in workflows) {
                syncWorkflowLocked(workflow)
            }
        }
    }

    /**
     * 按工作流 ID 重新同步其触发器注册（先取消旧句柄，再按最新画布重新注册）。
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
     * 取消并移除指定工作流关联的全部触发器注册。
     *
     * @param workflowId 工作流唯一标识
     */
    fun unscheduleWorkflow(workflowId: String) {
        synchronized(lock) {
            cancelWorkflowLocked(workflowId)
        }
    }

    /**
     * 查询指定工作流当前活跃的后台触发器数量。
     *
     * @param workflowId 工作流唯一标识
     * @return 活跃触发器数量
     */
    fun activeScheduleCount(workflowId: String): Int =
        synchronized(lock) {
            registrationsByWorkflow[workflowId]?.size ?: 0
        }

    /**
     * 容器关闭时清理全部活跃的触发器句柄。
     */
    @PreDestroy
    fun shutdown() {
        synchronized(lock) {
            for (registrations in registrationsByWorkflow.values) {
                registrations.forEach { it.cancel() }
            }
            registrationsByWorkflow.clear()
        }
    }

    private fun syncWorkflowLocked(workflow: WorkflowRecord) {
        cancelWorkflowLocked(workflow.id)
        if (!workflow.active) {
            return
        }
        val nodes = objectMapper.readValue(workflow.nodesJson, NODE_LIST_TYPE)
        val registered = ArrayList<TriggerRegistration>()

        for (node in nodes) {
            if (node.disabled || !WorkflowNodeTypes.isTrigger(node.type)) {
                continue
            }
            val handler = handlerByType[node.type] ?: continue
            val registration =
                handler.register(workflow.id, node) { triggerNodeId ->
                    fireTrigger(workflow.id, triggerNodeId)
                }
            if (registration != null) {
                registered.add(registration)
            }
        }

        if (registered.isNotEmpty()) {
            registrationsByWorkflow[workflow.id] = registered
        }
    }

    private fun cancelWorkflowLocked(workflowId: String) {
        registrationsByWorkflow.remove(workflowId)?.forEach { it.cancel() }
    }

    private fun fireTrigger(
        workflowId: String,
        triggerNodeId: String,
    ) {
        try {
            workflowRunner.startRun(workflowId = workflowId, triggerNodeId = triggerNodeId)
        } catch (ex: Exception) {
            log.warn(
                "Scheduled workflow trigger failed: workflowId={}, triggerNodeId={}, error={}",
                workflowId,
                triggerNodeId,
                ex.message,
            )
        }
    }

    companion object {
        private val NODE_LIST_TYPE = object : TypeReference<List<WorkflowNode>>() {}
    }
}
