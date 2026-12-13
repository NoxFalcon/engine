package com.mewrix.noxfalcon.engine.account

import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select

/**
 * 账户表 MyBatis 映射接口，作用于 `data.db`。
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
     * 新增账户记录。
     *
     * @param username 用户名
     * @param passwordHash Argon2id 密码哈希
     * @param createdAt 创建时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO accounts (username, password_hash, created_at)
        VALUES (#{username}, #{passwordHash}, #{createdAt})
        """,
    )
    fun insert(
        @Param("username") username: String,
        @Param("passwordHash") passwordHash: String,
        @Param("createdAt") createdAt: Long,
    )
}
