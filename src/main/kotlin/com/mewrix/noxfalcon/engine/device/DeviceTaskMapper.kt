package com.mewrix.noxfalcon.engine.device

import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 设备任务执行状态。
 */
enum class DeviceTaskStatus {
    PENDING,
    DISPATCHED,
    SUCCEEDED,
    FAILED,
    CANCELLED,
}

/**
 * 设备任务持久化记录，对应 `data.db` 的 `device_tasks` 表。
 *
 * @property taskId 任务唯一标识（UUID）
 * @property devicePublicKey 目标设备公钥
 * @property action 动作类型（如 `shell`）
 * @property script 脚本内容
 * @property timeoutSeconds 超时时间（秒）
 * @property status 任务状态
 * @property exitCode 进程退出码（未完成时为 `null`）
 * @property stdout 标准输出（未完成时为 `null`）
 * @property stderr 标准错误输出（未完成时为 `null`）
 * @property error 执行错误描述（未完成或无错误时为 `null`）
 * @property createdAt 创建时间（Unix 秒）
 * @property finishedAt 完成时间（Unix 秒，未完成时为 `null`）
 */
data class DeviceTaskRecord(
    val taskId: String,
    val devicePublicKey: String,
    val action: String,
    val script: String,
    val timeoutSeconds: Int,
    val status: String,
    val exitCode: Int?,
    val stdout: String?,
    val stderr: String?,
    val error: String?,
    val createdAt: Long,
    val finishedAt: Long?,
)

/**
 * 设备任务表 MyBatis 映射接口，作用于 `data.db` 的 `device_tasks` 表。
 */
interface DeviceTaskMapper {
    /**
     * 插入一条新设备任务。
     *
     * @param taskId 任务唯一标识
     * @param devicePublicKey 目标设备公钥
     * @param action 动作类型
     * @param script 脚本内容
     * @param timeoutSeconds 超时时间（秒）
     * @param status 初始状态
     * @param createdAt 创建时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO device_tasks (
            task_id, device_public_key, action, script, timeout_seconds, status, created_at
        ) VALUES (
            #{taskId}, #{devicePublicKey}, #{action}, #{script}, #{timeoutSeconds}, #{status}, #{createdAt}
        )
        """,
    )
    fun insert(
        @Param("taskId") taskId: String,
        @Param("devicePublicKey") devicePublicKey: String,
        @Param("action") action: String,
        @Param("script") script: String,
        @Param("timeoutSeconds") timeoutSeconds: Int,
        @Param("status") status: String,
        @Param("createdAt") createdAt: Long,
    )

    /**
     * 按任务 ID 查询任务详情。
     *
     * @param taskId 任务唯一标识
     * @return 任务记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT task_id, device_public_key, action, script, timeout_seconds, status,
               exit_code, stdout, stderr, error, created_at, finished_at
        FROM device_tasks
        WHERE task_id = #{taskId}
        """,
    )
    fun findByTaskId(
        @Param("taskId") taskId: String,
    ): DeviceTaskRecord?

    /**
     * 按设备公钥查询任务列表（按创建时间倒序）。
     *
     * @param devicePublicKey 目标设备公钥
     * @return 任务列表
     */
    @Select(
        """
        SELECT task_id, device_public_key, action, script, timeout_seconds, status,
               exit_code, stdout, stderr, error, created_at, finished_at
        FROM device_tasks
        WHERE device_public_key = #{devicePublicKey}
        ORDER BY created_at DESC
        """,
    )
    fun listByDevicePublicKey(
        @Param("devicePublicKey") devicePublicKey: String,
    ): List<DeviceTaskRecord>

    /**
     * 按设备公钥查询最近执行的任务列表（按创建时间倒序，限制返回条数）。
     *
     * @param devicePublicKey 目标设备公钥
     * @param limit 返回条数上限
     * @return 任务列表
     */
    @Select(
        """
        SELECT task_id, device_public_key, action, script, timeout_seconds, status,
               exit_code, stdout, stderr, error, created_at, finished_at
        FROM device_tasks
        WHERE device_public_key = #{devicePublicKey}
        ORDER BY created_at DESC, rowid DESC
        LIMIT #{limit}
        """,
    )
    fun listRecentByDevicePublicKey(
        @Param("devicePublicKey") devicePublicKey: String,
        @Param("limit") limit: Int,
    ): List<DeviceTaskRecord>

    /**
     * 更新任务状态（如从 `PENDING` 推进到 `DISPATCHED`）。
     *
     * @param taskId 任务唯一标识
     * @param status 目标状态
     * @return 受影响行数
     */
    @Update("UPDATE device_tasks SET status = #{status} WHERE task_id = #{taskId}")
    fun updateStatus(
        @Param("taskId") taskId: String,
        @Param("status") status: String,
    ): Int

    /**
     * 回写任务执行终态与输出（仅允许从非终态更新，防止重复回执覆盖）。
     *
     * @param taskId 任务唯一标识
     * @param status 终态（`SUCCEEDED` 或 `FAILED`）
     * @param exitCode 进程退出码
     * @param stdout 标准输出
     * @param stderr 标准错误输出
     * @param error 错误描述
     * @param finishedAt 完成时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE device_tasks
        SET status = #{status},
            exit_code = #{exitCode},
            stdout = #{stdout},
            stderr = #{stderr},
            error = #{error},
            finished_at = #{finishedAt}
        WHERE task_id = #{taskId} AND finished_at IS NULL
        """,
    )
    fun completeTask(
        @Param("taskId") taskId: String,
        @Param("status") status: String,
        @Param("exitCode") exitCode: Int?,
        @Param("stdout") stdout: String?,
        @Param("stderr") stderr: String?,
        @Param("error") error: String?,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 将启动前遗留的未完成设备任务收敛为 `FAILED`。
     *
     * @param error 错误描述
     * @param finishedAt 收敛时间戳（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE device_tasks
        SET status = 'FAILED',
            error = #{error},
            finished_at = #{finishedAt}
        WHERE finished_at IS NULL
        """,
    )
    fun failIncompleteTasks(
        @Param("error") error: String,
        @Param("finishedAt") finishedAt: Long,
    ): Int

    /**
     * 查询已超过自身超时时间与宽限期但仍未完成的设备任务。
     *
     * @param nowEpochSeconds 当前时间戳（Unix 秒）
     * @param graceSeconds 服务端宽限秒数
     * @return 超时未完成任务列表
     */
    @Select(
        """
        SELECT task_id, device_public_key, action, script, timeout_seconds, status,
               exit_code, stdout, stderr, error, created_at, finished_at
        FROM device_tasks
        WHERE finished_at IS NULL
          AND (created_at + timeout_seconds + #{graceSeconds}) <= #{nowEpochSeconds}
        ORDER BY created_at ASC
        """,
    )
    fun listTimedOutTasks(
        @Param("nowEpochSeconds") nowEpochSeconds: Long,
        @Param("graceSeconds") graceSeconds: Long,
    ): List<DeviceTaskRecord>
}
