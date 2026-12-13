package com.mewrix.noxfalcon.engine.session

import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 会话记录持久化实体，仅存储令牌摘要与有效期。
 *
 * @property tokenHash 令牌的 SHA-256 摘要
 * @property createdAt 创建时间（Unix 秒）
 * @property expiresAt 过期时间（Unix 秒）
 */
data class SessionRecord(
    val tokenHash: String,
    val createdAt: Long,
    val expiresAt: Long,
)

/**
 * 会话表 MyBatis 映射接口，作用于 `data.db`。
 */
interface SessionMapper {
    /**
     * 插入新的会话记录。
     *
     * @param tokenHash 令牌 SHA-256 摘要
     * @param createdAt 创建时间（Unix 秒）
     * @param expiresAt 过期时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO sessions (token_hash, created_at, expires_at)
        VALUES (#{tokenHash}, #{createdAt}, #{expiresAt})
        """,
    )
    fun insert(
        @Param("tokenHash") tokenHash: String,
        @Param("createdAt") createdAt: Long,
        @Param("expiresAt") expiresAt: Long,
    )

    /**
     * 按令牌摘要查询会话记录。
     *
     * @param tokenHash 令牌 SHA-256 摘要
     * @return 匹配的会话记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT token_hash, created_at, expires_at
        FROM sessions
        WHERE token_hash = #{tokenHash}
        """,
    )
    fun findByTokenHash(
        @Param("tokenHash") tokenHash: String,
    ): SessionRecord?

    /**
     * 刷新指定令牌的过期时间（滑动窗口续期）。
     *
     * @param tokenHash 令牌 SHA-256 摘要
     * @param expiresAt 新的过期时间（Unix 秒）
     */
    @Update(
        """
        UPDATE sessions
        SET expires_at = #{expiresAt}
        WHERE token_hash = #{tokenHash}
        """,
    )
    fun updateExpiresAt(
        @Param("tokenHash") tokenHash: String,
        @Param("expiresAt") expiresAt: Long,
    )

    /**
     * 删除指定令牌摘要对应的会话。
     *
     * @param tokenHash 令牌 SHA-256 摘要
     */
    @Delete("DELETE FROM sessions WHERE token_hash = #{tokenHash}")
    fun deleteByTokenHash(
        @Param("tokenHash") tokenHash: String,
    )

    /**
     * 清空所有会话（用于改密后全端踢下线）。
     */
    @Delete("DELETE FROM sessions")
    fun deleteAll()
}
