package com.mewrix.noxfalcon.engine.workflow

import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 工作流运行实例状态。
 */
enum class WorkflowRunStatus {
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
}

/**
 * 工作流节点运行状态。
 */
enum class WorkflowNodeStatus {
    PENDING,
    RUNNING,
    SUCCEEDED,
    FAILED,
    SKIPPED,
    CANCELLED,
}

/**
 * 工作流运行实例持久化记录，对应 `data.db` 的 `workflow_runs` 表。
 *
 * @property runId 运行实例唯一标识（UUID）
 * @property workflowId 所属工作流 ID
 * @property status 运行状态
 * @property error 失败原因（可选）
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 结束时间（Unix 秒，未结束时为 `null`）
 * @property triggerType 触发本次运行的触发器类型（可选）
 * @property runNumber 工作流内递增运行序号（可选）
 * @property runName 单次运行名称（可选）
 */
data class WorkflowRunRecord(
    val runId: String,
    val workflowId: String,
    val status: String,
    val error: String?,
    val startedAt: Long,
    val finishedAt: Long?,
    val triggerType: String? = null,
    val runNumber: Int? = null,
    val runName: String? = null,
)

/**
 * 全局工作流运行摘要记录（关联工作流名称），供全局运行历史视图使用。
 *
 * @property runId 运行实例唯一标识（UUID）
 * @property workflowId 所属工作流 ID
 * @property workflowName 所属工作流名称
 * @property status 运行状态
 * @property error 失败原因（可选）
 * @property startedAt 开始时间（Unix 秒）
 * @property finishedAt 结束时间（Unix 秒，未结束时为 `null`）
 * @property triggerType 触发本次运行的触发器类型（可选）
 * @property runNumber 工作流内递增运行序号（可选）
 * @property runName 单次运行名称（可选）
 */
data class WorkflowGlobalRunRecord(
    val runId: String,
    val workflowId: String,
    val workflowName: String,
    val status: String,
    val error: String?,
    val startedAt: Long,
    val finishedAt: Long?,
    val triggerType: String? = null,
    val runNumber: Int? = null,
    val runName: String? = null,
)

/**
 * 工作流节点运行记录，对应 `data.db` 的 `workflow_node_runs` 表。
 *
 * @property runId 所属运行实例 ID
 * @property nodeId 节点 ID
 * @property nodeType 节点类型
 * @property taskId 关联的设备任务 ID（非设备节点或未下发时为 `null`）
 * @property status 节点状态
 * @property outputJson 节点输出 JSON（可选）
 * @property error 错误描述（可选）
 * @property startedAt 开始时间（Unix 秒，未开始时为 `null`）
 * @property finishedAt 结束时间（Unix 秒，未结束时为 `null`）
 */
data class WorkflowNodeRunRecord(
    val runId: String,
    val nodeId: String,
    val nodeType: String,
    val taskId: String?,
    val status: String,
    val outputJson: String?,
    val error: String?,
    val startedAt: Long?,
    val finishedAt: Long?,
)

/**
 * 工作流运行记录 MyBatis 映射接口，作用于 `data.db` 的 `workflow_runs` 与 `workflow_node_runs` 表。
 */
interface WorkflowRunMapper {
    /**
     * 插入工作流运行实例。
     *
     * @param runId 运行实例 ID
     * @param workflowId 工作流 ID
     * @param status 初始状态
     * @param startedAt 开始时间（Unix 秒）
     */
    @Select(
        """
        SELECT CASE
            WHEN COALESCE(MAX(run_number), 0) > COUNT(*) THEN COALESCE(MAX(run_number), 0)
            ELSE COUNT(*)
        END + 1
        FROM workflow_runs
        WHERE workflow_id = #{workflowId}
        """,
    )
    fun nextRunNumber(
        @Param("workflowId") workflowId: String,
    ): Int

    /**
     * 插入工作流运行实例初始记录。
     *
     * @param runId 运行实例 ID
     * @param workflowId 工作流 ID
     * @param runNumber 工作流内递增运行序号
     * @param runName 单次运行名称
     * @param status 初始状态
     * @param startedAt 开始时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO workflow_runs (run_id, workflow_id, run_number, run_name, status, started_at)
        VALUES (#{runId}, #{workflowId}, #{runNumber}, #{runName}, #{status}, #{startedAt})
        """,
    )
    fun insertRun(
        @Param("runId") runId: String,
        @Param("workflowId") workflowId: String,
        @Param("runNumber") runNumber: Int,
        @Param("runName") runName: String,
        @Param("status") status: String,
        @Param("startedAt") startedAt: Long,
    )

    /**
     * 按运行 ID 查询运行实例。
     *
     * @param runId 运行实例 ID
     * @return 运行实例记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT r.run_id, r.workflow_id, r.status, r.error, r.started_at, r.finished_at,
               (SELECT nr.node_type FROM workflow_node_runs nr
                WHERE nr.run_id = r.run_id AND nr.node_type LIKE 'trigger.%' AND nr.status = 'SUCCEEDED'
                LIMIT 1) AS trigger_type,
               r.run_number, r.run_name
        FROM workflow_runs r
        WHERE r.run_id = #{runId}
        """,
    )
    fun findRunById(
        @Param("runId") runId: String,
    ): WorkflowRunRecord?

    /**
     * 查询每个工作流最近一次运行记录，供工作流列表摘要聚合展示。
     *
     * @return 各工作流最新运行记录列表
     */
    @Select(
        """
        SELECT r.run_id, r.workflow_id, r.status, r.error, r.started_at, r.finished_at,
               (SELECT nr.node_type FROM workflow_node_runs nr
                WHERE nr.run_id = r.run_id AND nr.node_type LIKE 'trigger.%' AND nr.status = 'SUCCEEDED'
                LIMIT 1) AS trigger_type,
               r.run_number, r.run_name
        FROM workflow_runs r
        INNER JOIN (
            SELECT workflow_id, MAX(rowid) AS max_rowid
            FROM workflow_runs
            GROUP BY workflow_id
        ) latest ON r.rowid = latest.max_rowid
        """,
    )
    fun listLatestRunsByWorkflow(): List<WorkflowRunRecord>

    /**
     * 查询每个工作流最近 N 次运行记录（按开始时间升序返回，便于直接绘制构建条形图）。
     *
     * @param limitPerWorkflow 每个工作流保留的最多运行条数
     * @return 各工作流近期运行记录列表
     */
    @Select(
        """
        SELECT run_id, workflow_id, status, error, started_at, finished_at, NULL AS trigger_type,
               run_number, run_name
        FROM (
            SELECT
                run_id,
                workflow_id,
                status,
                error,
                started_at,
                finished_at,
                run_number,
                run_name,
                rowid AS row_seq,
                ROW_NUMBER() OVER (PARTITION BY workflow_id ORDER BY started_at DESC, rowid DESC) AS rn
            FROM workflow_runs
        ) ranked
        WHERE rn <= #{limitPerWorkflow}
        ORDER BY started_at ASC, row_seq ASC
        """,
    )
    fun listRecentRunsPerWorkflow(
        @Param("limitPerWorkflow") limitPerWorkflow: Int = 20,
    ): List<WorkflowRunRecord>

    /**
     * 查询指定工作流的全部运行记录（按开始时间倒序）。
     *
     * @param workflowId 工作流 ID
     * @return 运行记录列表
     */
    @Select(
        """
        <script>
        SELECT r.run_id, r.workflow_id, r.status, r.error, r.started_at, r.finished_at,
               (SELECT nr.node_type FROM workflow_node_runs nr
                WHERE nr.run_id = r.run_id AND nr.node_type LIKE 'trigger.%' AND nr.status = 'SUCCEEDED'
                LIMIT 1) AS trigger_type,
               r.run_number, r.run_name
        FROM workflow_runs r
        WHERE r.workflow_id = #{workflowId}
        <if test="status != null">
            AND r.status = #{status}
        </if>
        ORDER BY r.started_at DESC, r.rowid DESC
        LIMIT #{limit}
        </script>
        """,
    )
    fun listRunsByWorkflowId(
        @Param("workflowId") workflowId: String,
        @Param("status") status: String? = null,
        @Param("limit") limit: Int = DEFAULT_RUNS_LIMIT,
    ): List<WorkflowRunRecord>

    /**
     * 跨工作流查询全局运行历史（按开始时间倒序），支持状态、工作流 ID 与条数过滤。
     *
     * @param status 可选运行状态筛选
     * @param workflowId 可选所属工作流 ID 筛选
     * @param limit 最大返回条数
     * @return 全局运行摘要列表
     */
    @Select(
        """
        <script>
        SELECT r.run_id, r.workflow_id, w.name AS workflow_name, r.status, r.error, r.started_at, r.finished_at,
               (SELECT nr.node_type FROM workflow_node_runs nr
                WHERE nr.run_id = r.run_id AND nr.node_type LIKE 'trigger.%' AND nr.status = 'SUCCEEDED'
                LIMIT 1) AS trigger_type,
               r.run_number, r.run_name
        FROM workflow_runs r
        INNER JOIN workflows w ON r.workflow_id = w.id
        <where>
            <if test="status != null">
                r.status = #{status}
            </if>
            <if test="workflowId != null">
                AND r.workflow_id = #{workflowId}
            </if>
        </where>
        ORDER BY r.started_at DESC, r.rowid DESC
        LIMIT #{limit}
        </script>
        """,
    )
    fun listAllRuns(
        @Param("status") status: String? = null,
        @Param("workflowId") workflowId: String? = null,
        @Param("limit") limit: Int = DEFAULT_RUNS_LIMIT,
    ): List<WorkflowGlobalRunRecord>

    /**
     * 收敛工作流运行实例为终态。
     *
     * @param runId 运行实例 ID
     * @param status 终态（`SUCCEEDED` / `FAILED`）
     * @param error 失败原因（可选）
     * @param finishedAt 完成时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE workflow_runs
        SET status = #{status},
            error = #{error},
            finished_at = #{finishedAt}
        WHERE run_id = #{runId} AND finished_at IS NULL
        """,
    )
    fun completeRun(
        @Param("runId") runId: String,
        @Param("status") status: String,
        @Param("error") error: String?,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 插入节点运行初始记录。
     *
     * @param runId 运行实例 ID
     * @param nodeId 节点 ID
     * @param nodeType 节点类型
     * @param status 初始状态
     */
    @Insert(
        """
        INSERT INTO workflow_node_runs (run_id, node_id, node_type, status)
        VALUES (#{runId}, #{nodeId}, #{nodeType}, #{status})
        """,
    )
    fun insertNodeRun(
        @Param("runId") runId: String,
        @Param("nodeId") nodeId: String,
        @Param("nodeType") nodeType: String,
        @Param("status") status: String,
    )

    /**
     * 查询某次运行的全部节点状态。
     *
     * @param runId 运行实例 ID
     * @return 节点运行记录列表
     */
    @Select(
        """
        SELECT run_id, node_id, node_type, task_id, status, output_json, error, started_at, finished_at
        FROM workflow_node_runs
        WHERE run_id = #{runId}
        ORDER BY
            CASE WHEN node_type LIKE 'trigger.%' THEN 0 ELSE 1 END ASC,
            CASE WHEN status = 'SKIPPED' THEN 1 ELSE 0 END ASC,
            COALESCE(started_at, 9999999999) ASC,
            COALESCE(finished_at, 9999999999) ASC,
            rowid ASC
        """,
    )
    fun listNodeRuns(
        @Param("runId") runId: String,
    ): List<WorkflowNodeRunRecord>

    /**
     * 按设备任务 ID 反查对应的节点运行记录。
     *
     * @param taskId 设备任务 ID
     * @return 节点运行记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT run_id, node_id, node_type, task_id, status, output_json, error, started_at, finished_at
        FROM workflow_node_runs
        WHERE task_id = #{taskId}
        """,
    )
    fun findNodeRunByTaskId(
        @Param("taskId") taskId: String,
    ): WorkflowNodeRunRecord?

    /**
     * 将节点更新为运行中并绑定下发的设备任务 ID。
     *
     * @param runId 运行实例 ID
     * @param nodeId 节点 ID
     * @param taskId 设备任务 ID
     * @param startedAt 开始时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE workflow_node_runs
        SET status = 'RUNNING',
            task_id = #{taskId},
            started_at = #{startedAt}
        WHERE run_id = #{runId} AND node_id = #{nodeId}
        """,
    )
    fun markNodeRunning(
        @Param("runId") runId: String,
        @Param("nodeId") nodeId: String,
        @Param("taskId") taskId: String,
        @Param("startedAt") startedAt: Long,
    ): Int

    /**
     * 更新节点为终态（`SUCCEEDED` / `FAILED` / `SKIPPED`）。
     *
     * @param runId 运行实例 ID
     * @param nodeId 节点 ID
     * @param status 终态
     * @param outputJson 输出 JSON（可选）
     * @param error 错误信息（可选）
     * @param startedAt 开始时间（Unix 秒）
     * @param finishedAt 结束时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE workflow_node_runs
        SET status = #{status},
            output_json = #{outputJson},
            error = #{error},
            started_at = COALESCE(started_at, #{startedAt}),
            finished_at = #{finishedAt}
        WHERE run_id = #{runId} AND node_id = #{nodeId}
        """,
    )
    fun completeNodeRun(
        @Param("runId") runId: String,
        @Param("nodeId") nodeId: String,
        @Param("status") status: String,
        @Param("outputJson") outputJson: String?,
        @Param("error") error: String?,
        @Param("startedAt") startedAt: Long,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 将启动前遗留的未结束节点收敛为终态（`RUNNING` 记为 `FAILED`，`PENDING` 记为 `SKIPPED`）。
     *
     * @param error 运行中节点的错误描述
     * @param finishedAt 收敛时间戳（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE workflow_node_runs
        SET status = CASE WHEN status = 'RUNNING' THEN 'FAILED' ELSE 'SKIPPED' END,
            error = CASE WHEN status = 'RUNNING' THEN #{error} ELSE error END,
            started_at = COALESCE(started_at, #{finishedAt}),
            finished_at = #{finishedAt}
        WHERE finished_at IS NULL
          AND status IN ('RUNNING', 'PENDING')
        """,
    )
    fun failIncompleteNodeRuns(
        @Param("error") error: String,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 将启动前遗留的未结束工作流运行实例收敛为 `FAILED`。
     *
     * @param error 错误描述
     * @param finishedAt 收敛时间戳（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE workflow_runs
        SET status = 'FAILED',
            error = #{error},
            finished_at = #{finishedAt}
        WHERE finished_at IS NULL
        """,
    )
    fun failIncompleteRuns(
        @Param("error") error: String,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    companion object {
        const val DEFAULT_RUNS_LIMIT = 50
    }
}
