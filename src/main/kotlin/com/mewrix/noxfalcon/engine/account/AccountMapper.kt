package com.mewrix.noxfalcon.engine.account

import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 单用户账户持久化实体。
 *
 * @property id 固定主键 `1`
 * @property username 用户名
 * @property passwordHash Argon2id 密码哈希
 * @property createdAt 创建时间（Unix 秒）
 */
data class AccountRecord(
    val id: Long,
    val username: String,
    val passwordHash: String,
    val createdAt: Long,
)

/**
 * 账户表 MyBatis 映射接口，作用于 `data.db`（固定单用户 `id = 1`）。
 */
interface AccountMapper {
    /**
     * 统计当前账户总数。
     *
     * @return 账户数量
     */
    @Select("SELECT COUNT(*) FROM accounts")
    fun count(): Int

    /**
     * 查询唯一的系统账户记录（`id = 1`）。
     *
     * @return 账户记录，未初始化时返回 `null`
     */
    @Select(
        """
        SELECT id, username, password_hash, created_at
        FROM accounts
        WHERE id = 1
        """,
    )
    fun findSingle(): AccountRecord?

    /**
     * 根据用户名查询密码哈希。
     *
     * @param username 用户名
     * @return 密码哈希串，不存在时返回 `null`
     */
    @Select("SELECT password_hash FROM accounts WHERE username = #{username}")
    fun findPasswordHashByUsername(
        @Param("username") username: String,
    ): String?

    /**
     * 新增唯一账户记录（固定 `id = 1`）。
     *
     * @param username 用户名
     * @param passwordHash Argon2id 密码哈希
     * @param createdAt 创建时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO accounts (id, username, password_hash, created_at)
        VALUES (1, #{username}, #{passwordHash}, #{createdAt})
        """,
    )
    fun insert(
        @Param("username") username: String,
        @Param("passwordHash") passwordHash: String,
        @Param("createdAt") createdAt: Long,
    )

    /**
     * 更新唯一账户（`id = 1`）的用户名。
     *
     * @param username 新用户名
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE accounts
        SET username = #{username}
        WHERE id = 1
        """,
    )
    fun updateUsername(
        @Param("username") username: String,
    ): Int

    /**
     * 更新唯一账户（`id = 1`）的密码哈希。
     *
     * @param passwordHash 新的 Argon2id 密码哈希
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE accounts
        SET password_hash = #{passwordHash}
        WHERE id = 1
        """,
    )
    fun updatePasswordHash(
        @Param("passwordHash") passwordHash: String,
    ): Int
}
