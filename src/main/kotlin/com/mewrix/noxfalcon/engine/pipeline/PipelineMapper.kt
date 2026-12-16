package com.mewrix.noxfalcon.engine.pipeline

import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 流水线持久化记录（对应 `data.db` 的 `pipelines` 表）。
 *
 * @property id 流水线唯一标识
 * @property name 流水线名称
 * @property description 流水线描述
 * @property script Groovy 流水线脚本文本
 * @property createdAt 创建时间（Unix 秒）
 * @property updatedAt 最后更新时间（Unix 秒）
 */
data class PipelineRecord(
    val id: String,
    val name: String,
    val description: String,
    val script: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 流水线表 MyBatis 映射接口，作用于 `data.db` 的 `pipelines` 表。
 */
interface PipelineMapper {
    /**
     * 按最后更新时间倒序查询全部流水线记录。
     *
     * @return 流水线记录列表
     */
    @Select(
        """
        SELECT id, name, description, script, created_at, updated_at
        FROM pipelines
        ORDER BY updated_at DESC
        """,
    )
    fun listAll(): List<PipelineRecord>

    /**
     * 按流水线 ID 查询单条记录。
     *
     * @param id 流水线唯一标识
     * @return 流水线记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT id, name, description, script, created_at, updated_at
        FROM pipelines
        WHERE id = #{id}
        """,
    )
    fun findById(
        @Param("id") id: String,
    ): PipelineRecord?

    /**
     * 插入新的流水线记录。
     *
     * @param id 流水线唯一标识
     * @param name 流水线名称
     * @param description 流水线描述
     * @param script Groovy 脚本文本
     * @param createdAt 创建时间（Unix 秒）
     * @param updatedAt 更新时间（Unix 秒）
     * @return 受影响行数
     */
    @Insert(
        """
        INSERT INTO pipelines (id, name, description, script, created_at, updated_at)
        VALUES (#{id}, #{name}, #{description}, #{script}, #{createdAt}, #{updatedAt})
        """,
    )
    fun insert(
        @Param("id") id: String,
        @Param("name") name: String,
        @Param("description") description: String,
        @Param("script") script: String,
        @Param("createdAt") createdAt: Long,
        @Param("updatedAt") updatedAt: Long,
    ): Int

    /**
     * 更新指定流水线的名称、描述、脚本文本与更新时间。
     *
     * @param id 流水线唯一标识
     * @param name 流水线名称
     * @param description 流水线描述
     * @param script Groovy 脚本文本
     * @param updatedAt 更新时间（Unix 秒）
     * @return 受影响行数（`1` 表示更新成功，`0` 表示记录不存在）
     */
    @Update(
        """
        UPDATE pipelines
        SET name = #{name},
            description = #{description},
            script = #{script},
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """,
    )
    fun update(
        @Param("id") id: String,
        @Param("name") name: String,
        @Param("description") description: String,
        @Param("script") script: String,
        @Param("updatedAt") updatedAt: Long,
    ): Int

    /**
     * 按流水线 ID 删除记录。
     *
     * @param id 流水线唯一标识
     * @return 受影响行数（`1` 表示删除成功，`0` 表示记录不存在）
     */
    @Delete("DELETE FROM pipelines WHERE id = #{id}")
    fun deleteById(
        @Param("id") id: String,
    ): Int
}
