package com.mewrix.noxfalcon.engine.pipeline

import com.mewrix.noxfalcon.engine.pipeline.dsl.PipelineTrigger
import com.mewrix.noxfalcon.engine.pipeline.dsl.TriggersDsl
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * 基于 `triggers { cron('...') }` 的流水线定时触发调度器。
 */
@Component
class PipelineCronScheduler(
    private val pipelineMapper: PipelineMapper,
    private val pipelineDsl: PipelineDsl,
    private val pipelineScheduler: PipelineScheduler,
) {
    private val lastEvaluatedAt = ConcurrentHashMap<String, ZonedDateTime>()

    /**
     * 每 10 秒巡检一次已配置 Cron 触发器的流水线，到期时自动入队执行。
     */
    @Scheduled(fixedDelay = POLL_INTERVAL_MS)
    fun pollScheduledPipelines() {
        evaluateDuePipelines(ZonedDateTime.now())
    }

    /**
     * 评估指定时间点下所有到期应触发的 Cron 流水线并提交至调度器。
     *
     * @param now 当前评估时间
     * @return 本次触发入队的流水线运行数
     */
    fun evaluateDuePipelines(now: ZonedDateTime = ZonedDateTime.now()): Int {
        val records = pipelineMapper.listAll()
        val activeIds = records.mapTo(HashSet()) { it.id }
        lastEvaluatedAt.keys.removeIf { it !in activeIds }

        var triggeredCount = 0
        for (record in records) {
            val definition = runCatching { pipelineDsl.validateForSave(record.script) }.getOrNull() ?: continue
            val cronTrigger = definition.triggers.filterIsInstance<PipelineTrigger.Cron>().firstOrNull() ?: continue

            val previous = lastEvaluatedAt.putIfAbsent(record.id, now)
            if (previous == null) {
                // 首次发现该流水线时仅建立基准时间点，避免重启或新建时补发历史触发
                continue
            }

            val cronExpr =
                runCatching { TriggersDsl.parseCronExpression(cronTrigger.expression) }.getOrNull() ?: continue
            val nextFire = cronExpr.next(previous)
            if (nextFire != null && !nextFire.isAfter(now)) {
                lastEvaluatedAt[record.id] = now
                runCatching {
                    pipelineScheduler.enqueue(pipelineId = record.id, script = record.script)
                    triggeredCount++
                    logger.info(
                        "Triggered scheduled pipeline run: pipelineId={}, cron={}",
                        record.id,
                        cronTrigger.expression,
                    )
                }.onFailure { ex ->
                    logger.warn("Failed to enqueue scheduled pipeline {}: {}", record.id, ex.message)
                }
            }
        }
        return triggeredCount
    }

    companion object {
        private val logger = LoggerFactory.getLogger(PipelineCronScheduler::class.java)
        private const val POLL_INTERVAL_MS = 10_000L
    }
}
