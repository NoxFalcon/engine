package com.mewrix.noxfalcon.engine.device

import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * 设备表 MyBatis 映射接口，作用于 `data.db` 的 `devices` 表。
 */
interface DeviceMapper {
    /**
     * 按规范化后的 Ed25519 公钥查询已注册设备。
     *
     * @param publicKey 规范化后的无填充 Base64URL Ed25519 公钥
     * @return 设备记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT public_key, enc_public_key, name, registered_at, updated_at
        FROM devices
        WHERE public_key = #{publicKey}
        """,
    )
    fun findByPublicKey(
        @Param("publicKey") publicKey: String,
    ): RegisteredDevice?

    /**
     * 按注册时间倒序查询全部已注册设备。
     *
     * @return 已注册设备列表
     */
    @Select(
        """
        SELECT public_key, enc_public_key, name, registered_at, updated_at
        FROM devices
        ORDER BY registered_at DESC
        """,
    )
    fun listAll(): List<RegisteredDevice>

    /**
     * 按规范化后的 Ed25519 公钥删除已注册设备。
     *
     * @param publicKey 规范化后的无填充 Base64URL Ed25519 公钥
     * @return 受影响行数（`1` 表示删除成功，`0` 表示设备不存在）
     */
    @Delete("DELETE FROM devices WHERE public_key = #{publicKey}")
    fun deleteByPublicKey(
        @Param("publicKey") publicKey: String,
    ): Int

    /**
     * 原子插入新设备记录；若主键 `public_key` 已存在则忽略并返回 `0`。
     *
     * @param publicKey 规范化后的 Ed25519 签名公钥
     * @param encPublicKey 规范化后的 X25519 加密公钥
     * @param name 设备显示名称
     * @param registeredAt 注册时间（Unix 秒）
     * @param updatedAt 更新时间（Unix 秒）
     * @return 受影响行数（`1` 表示插入成功，`0` 表示公钥冲突）
     */
    @Insert(
        """
        INSERT OR IGNORE INTO devices (public_key, enc_public_key, name, registered_at, updated_at)
        VALUES (#{publicKey}, #{encPublicKey}, #{name}, #{registeredAt}, #{updatedAt})
        """,
    )
    fun insertIfAbsent(
        @Param("publicKey") publicKey: String,
        @Param("encPublicKey") encPublicKey: String,
        @Param("name") name: String,
        @Param("registeredAt") registeredAt: Long,
        @Param("updatedAt") updatedAt: Long,
    ): Int

    /**
     * 按设备公钥更新设备显示名称与更新时间。
     *
     * @param publicKey 规范化后的 Ed25519 公钥
     * @param name 新设备名称
     * @param updatedAt 更新时间（Unix 秒）
     * @return 受影响行数
     */
    @Update(
        """
        UPDATE devices
        SET name = #{name},
            updated_at = #{updatedAt}
        WHERE public_key = #{publicKey}
        """,
    )
    fun updateName(
        @Param("publicKey") publicKey: String,
        @Param("name") name: String,
        @Param("updatedAt") updatedAt: Long,
    ): Int
}
