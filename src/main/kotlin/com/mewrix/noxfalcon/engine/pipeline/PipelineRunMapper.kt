package com.mewrix.noxfalcon.engine.pipeline

import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 流水线单次运行持久化记录（对应 `data.db` 的 `pipeline_runs` 表）。
 *
 * @property runId 运行唯一标识
 * @property pipelineId 所属流水线 ID
 * @property status 运行状态
 * @property devicePublicKey 匹配到的目标设备公钥
 * @property workspacePath 预分配后的工作目录路径
 * @property errorMessage 错误或等待描述
 * @property durationMs 执行耗时（毫秒）
 * @property queuedAt 入队时间（Unix 秒）
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 完成时间（Unix 秒）
 */
data class PipelineRunRecord(
    val runId: String,
    val pipelineId: String,
    val status: String,
    val devicePublicKey: String?,
    val workspacePath: String?,
    val errorMessage: String?,
    val durationMs: Long?,
    val queuedAt: Long,
    val startedAt: Long?,
    val finishedAt: Long?,
)

/**
 * 流水线任务步骤执行持久化记录（对应 `data.db` 的 `pipeline_task_runs` 表）。
 *
 * @property id 任务步骤运行唯一标识
 * @property runId 所属流水线运行 ID
 * @property taskName 任务名称
 * @property stepIndex 步骤顺序号（从 1 开始）
 * @property script 执行的 Shell 脚本内容
 * @property deviceTaskId 关联的设备原子任务 ID
 * @property status 步骤执行状态
 * @property exitCode 进程退出码
 * @property stdout 标准输出内容
 * @property stderr 标准错误内容
 * @property errorMessage 错误描述
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 完成时间（Unix 秒）
 */
data class PipelineTaskRunRecord(
    val id: String,
    val runId: String,
    val taskName: String,
    val stepIndex: Int,
    val script: String,
    val deviceTaskId: String?,
    val status: String,
    val exitCode: Int?,
    val stdout: String?,
    val stderr: String?,
    val errorMessage: String?,
    val startedAt: Long,
    val finishedAt: Long?,
)

/**
 * 流水线运行记录与任务步骤 MyBatis 映射接口，作用于 `data.db`。
 */
interface PipelineRunMapper {
    /**
     * 插入新的流水线运行记录。
     *
     * @param runId 运行唯一标识
     * @param pipelineId 流水线唯一标识
     * @param status 初始状态
     * @param errorMessage 初始说明或错误
     * @param queuedAt 入队时间（Unix 秒）
     * @return 受影响行数
     */
    @Insert(
        """
        INSERT INTO pipeline_runs (run_id, pipeline_id, status, error_message, queued_at)
        VALUES (#{runId}, #{pipelineId}, #{status}, #{errorMessage}, #{queuedAt})
        """,
    )
    fun insertRun(
        @Param("runId") runId: String,
        @Param("pipelineId") pipelineId: String,
        @Param("status") status: String,
        @Param("errorMessage") errorMessage: String?,
        @Param("queuedAt") queuedAt: Long,
    ): Int

    /**
     * 标记流水线运行进入 `RUNNING` 状态。
     *
     * @param runId 运行唯一标识
     * @param startedAt 开始时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE pipeline_runs
        SET status = 'RUNNING',
            error_message = NULL,
            started_at = #{startedAt}
        WHERE run_id = #{runId}
        """,
    )
    fun markRunStarted(
        @Param("runId") runId: String,
        @Param("startedAt") startedAt: Long,
    ): Int

    /**
     * 更新流水线运行终态结果。
     *
     * @param runId 运行唯一标识
     * @param status 终态状态
     * @param devicePublicKey 目标设备公钥
     * @param workspacePath 工作目录路径
     * @param errorMessage 错误描述
     * @param durationMs 耗时（毫秒）
     * @param finishedAt 完成时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE pipeline_runs
        SET status = #{status},
            device_public_key = #{devicePublicKey},
            workspace_path = #{workspacePath},
            error_message = #{errorMessage},
            duration_ms = #{durationMs},
            finished_at = #{finishedAt}
        WHERE run_id = #{runId}
        """,
    )
    fun completeRun(
        @Param("runId") runId: String,
        @Param("status") status: String,
        @Param("devicePublicKey") devicePublicKey: String?,
        @Param("workspacePath") workspacePath: String?,
        @Param("errorMessage") errorMessage: String?,
        @Param("durationMs") durationMs: Long?,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 按运行 ID 查询单条流水线运行记录。
     *
     * @param runId 运行唯一标识
     * @return 运行记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT run_id, pipeline_id, status, device_public_key, workspace_path,
               error_message, duration_ms, queued_at, started_at, finished_at
        FROM pipeline_runs
        WHERE run_id = #{runId}
        """,
    )
    fun findRunById(
        @Param("runId") runId: String,
    ): PipelineRunRecord?

    /**
     * 按入队时间倒序查询指定流水线的全部运行记录。
     *
     * @param pipelineId 流水线唯一标识
     * @return 运行记录列表
     */
    @Select(
        """
        SELECT run_id, pipeline_id, status, device_public_key, workspace_path,
               error_message, duration_ms, queued_at, started_at, finished_at
        FROM pipeline_runs
        WHERE pipeline_id = #{pipelineId}
        ORDER BY queued_at DESC, rowid DESC
        """,
    )
    fun listRunsByPipelineId(
        @Param("pipelineId") pipelineId: String,
    ): List<PipelineRunRecord>

    /**
     * 跨流水线按入队时间倒序查询最近运行记录。
     *
     * @param limit 最大返回条数
     * @return 最近运行记录列表
     */
    @Select(
        """
        SELECT run_id, pipeline_id, status, device_public_key, workspace_path,
               error_message, duration_ms, queued_at, started_at, finished_at
        FROM pipeline_runs
        ORDER BY queued_at DESC, rowid DESC
        LIMIT #{limit}
        """,
    )
    fun listRecentRuns(
        @Param("limit") limit: Int,
    ): List<PipelineRunRecord>

    /**
     * 服务启动时收敛遗留的未完成流水线运行记录。
     *
     * @param error 收敛错误说明
     * @param finishedAt 收敛时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE pipeline_runs
        SET status = 'FAILED',
            error_message = #{error},
            finished_at = #{finishedAt}
        WHERE status IN ('QUEUED', 'RUNNING')
        """,
    )
    fun failIncompleteRuns(
        @Param("error") error: String,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 插入单条任务步骤执行记录。
     *
     * @param id 步骤运行唯一标识
     * @param runId 所属流水线运行 ID
     * @param taskName 任务名称
     * @param stepIndex 步骤序号
     * @param script 执行脚本
     * @param status 初始状态
     * @param startedAt 开始时间（Unix 秒）
     * @return 受影响行数
     */
    @Insert(
        """
        INSERT INTO pipeline_task_runs (id, run_id, task_name, step_index, script, status, started_at)
        VALUES (#{id}, #{runId}, #{taskName}, #{stepIndex}, #{script}, #{status}, #{startedAt})
        """,
    )
    fun insertTaskRun(
        @Param("id") id: String,
        @Param("runId") runId: String,
        @Param("taskName") taskName: String,
        @Param("stepIndex") stepIndex: Int,
        @Param("script") script: String,
        @Param("status") status: String,
        @Param("startedAt") startedAt: Long,
    ): Int

    /**
     * 回写任务步骤终态与执行日志。
     *
     * @param id 步骤运行唯一标识
     * @param deviceTaskId 关联设备任务 ID
     * @param status 终态状态
     * @param exitCode 退出码
     * @param stdout 标准输出
     * @param stderr 标准错误
     * @param errorMessage 错误说明
     * @param finishedAt 完成时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE pipeline_task_runs
        SET device_task_id = #{deviceTaskId},
            status = #{status},
            exit_code = #{exitCode},
            stdout = #{stdout},
            stderr = #{stderr},
            error_message = #{errorMessage},
            finished_at = #{finishedAt}
        WHERE id = #{id}
        """,
    )
    fun completeTaskRun(
        @Param("id") id: String,
        @Param("deviceTaskId") deviceTaskId: String?,
        @Param("status") status: String,
        @Param("exitCode") exitCode: Int?,
        @Param("stdout") stdout: String?,
        @Param("stderr") stderr: String?,
        @Param("errorMessage") errorMessage: String?,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 按步骤顺序查询指定运行下的全部任务步骤执行记录。
     *
     * @param runId 所属流水线运行 ID
     * @return 任务步骤执行记录列表
     */
    @Select(
        """
        SELECT id, run_id, task_name, step_index, script, device_task_id,
               status, exit_code, stdout, stderr, error_message, started_at, finished_at
        FROM pipeline_task_runs
        WHERE run_id = #{runId}
        ORDER BY step_index ASC
        """,
    )
    fun listTaskRunsByRunId(
        @Param("runId") runId: String,
    ): List<PipelineTaskRunRecord>
}
