package com.mewrix.noxfalcon.engine.workflow

import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 工作流持久化记录，对应 `data.db` 的 `workflows` 表。
 *
 * @property id 工作流唯一标识（UUID）
 * @property name 工作流名称
 * @property description 工作流描述（可选）
 * @property nodesJson 节点定义 JSON 字符串
 * @property edgesJson 有向边定义 JSON 字符串
 * @property active 是否处于启用状态（停用时不调度定时触发器）
 * @property createdAt 创建时间（Unix 秒）
 * @property updatedAt 最近更新时间（Unix 秒）
 */
data class WorkflowRecord(
    val id: String,
    val name: String,
    val description: String?,
    val nodesJson: String,
    val edgesJson: String,
    val active: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 工作流表 MyBatis 映射接口，作用于 `data.db` 的 `workflows` 表。
 */
interface WorkflowMapper {
    /**
     * 插入新工作流定义。
     *
     * @param id 工作流唯一标识
     * @param name 工作流名称
     * @param description 工作流描述
     * @param nodesJson 节点定义 JSON
     * @param edgesJson 有向边定义 JSON
     * @param createdAt 创建时间（Unix 秒）
     * @param updatedAt 更新时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO workflows (id, name, description, nodes_json, edges_json, active, created_at, updated_at)
        VALUES (#{id}, #{name}, #{description}, #{nodesJson}, #{edgesJson}, #{active}, #{createdAt}, #{updatedAt})
        """,
    )
    fun insert(
        @Param("id") id: String,
        @Param("name") name: String,
        @Param("description") description: String?,
        @Param("nodesJson") nodesJson: String,
        @Param("edgesJson") edgesJson: String,
        @Param("active") active: Boolean,
        @Param("createdAt") createdAt: Long,
        @Param("updatedAt") updatedAt: Long,
    )

    /**
     * 按 ID 查询工作流详情。
     *
     * @param id 工作流唯一标识
     * @return 工作流记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT id, name, description, nodes_json, edges_json, active, created_at, updated_at
        FROM workflows
        WHERE id = #{id}
        """,
    )
    fun findById(
        @Param("id") id: String,
    ): WorkflowRecord?

    /**
     * 按更新时间倒序查询全部工作流。
     *
     * @return 工作流记录列表
     */
    @Select(
        """
        SELECT id, name, description, nodes_json, edges_json, active, created_at, updated_at
        FROM workflows
        ORDER BY updated_at DESC
        """,
    )
    fun listAll(): List<WorkflowRecord>

    /**
     * 更新已有工作流定义。
     *
     * @param id 工作流唯一标识
     * @param name 工作流名称
     * @param description 工作流描述
     * @param nodesJson 节点定义 JSON
     * @param edgesJson 有向边定义 JSON
     * @param active 是否启用
     * @param updatedAt 更新时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE workflows
        SET name = #{name},
            description = #{description},
            nodes_json = #{nodesJson},
            edges_json = #{edgesJson},
            active = #{active},
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """,
    )
    fun update(
        @Param("id") id: String,
        @Param("name") name: String,
        @Param("description") description: String?,
        @Param("nodesJson") nodesJson: String,
        @Param("edgesJson") edgesJson: String,
        @Param("active") active: Boolean,
        @Param("updatedAt") updatedAt: Long,
    ): Int

    /**
     * 单独切换工作流启用/停用状态。
     *
     * @param id 工作流唯一标识
     * @param active 目标启用状态
     * @param updatedAt 更新时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE workflows
        SET active = #{active},
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """,
    )
    fun updateActive(
        @Param("id") id: String,
        @Param("active") active: Boolean,
        @Param("updatedAt") updatedAt: Long,
    ): Int

    /**
     * 按 ID 删除工作流。
     *
     * @param id 工作流唯一标识
     * @return 受影响行数
     */
    @Delete("DELETE FROM workflows WHERE id = #{id}")
    fun deleteById(
        @Param("id") id: String,
    ): Int
}
