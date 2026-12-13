package com.mewrix.noxfalcon.engine.device

import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param

/**
 * 一次性设备注册码表 MyBatis 映射接口，作用于 `data.db` 的 `device_enrollment_tokens` 表。
 */
interface DeviceEnrollmentTokenMapper {
    /**
     * 写入新签发的一次性注册码摘要。
     *
     * @param tokenHash 注册码 SHA-256 十六进制摘要
     * @param expiresAt 过期时间（Unix 秒）
     * @param createdAt 创建时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO device_enrollment_tokens (token_hash, expires_at, created_at)
        VALUES (#{tokenHash}, #{expiresAt}, #{createdAt})
        """,
    )
    fun insert(
        @Param("tokenHash") tokenHash: String,
        @Param("expiresAt") expiresAt: Long,
        @Param("createdAt") createdAt: Long,
    )

    /**
     * 原子消费未过期的注册码；返回受影响行数 `1` 表示消费成功，并发重复消费仅有一方成功。
     *
     * @param tokenHash 注册码 SHA-256 十六进制摘要
     * @param now 当前时间（Unix 秒）
     * @return 受影响行数
     */
    @Delete(
        """
        DELETE FROM device_enrollment_tokens
        WHERE token_hash = #{tokenHash} AND expires_at > #{now}
        """,
    )
    fun consumeValid(
        @Param("tokenHash") tokenHash: String,
        @Param("now") now: Long,
    ): Int

    /**
     * 清理已过期的注册码记录。
     *
     * @param now 当前时间（Unix 秒）
     * @return 清理记录数
     */
    @Delete("DELETE FROM device_enrollment_tokens WHERE expires_at <= #{now}")
    fun deleteExpired(
        @Param("now") now: Long,
    ): Int
}
