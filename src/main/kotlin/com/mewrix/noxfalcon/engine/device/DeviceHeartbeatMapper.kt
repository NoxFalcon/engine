package com.mewrix.noxfalcon.engine.device

import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select

/**
 * 设备心跳运行信息持久化记录，对应 `data.db` 的 `device_heartbeats` 表。
 *
 * @property publicKey 规范化后的 Ed25519 公钥（外键关联 `devices.public_key`）
 * @property os 操作系统名称
 * @property arch CPU 架构
 * @property agentVersion `talon` 版本号
 * @property lastSeenAt 最近一次心跳时间（Unix 秒）
 */
data class DeviceHeartbeatRecord(
    val publicKey: String,
    val os: String,
    val arch: String,
    val agentVersion: String,
    val lastSeenAt: Long,
)

/**
 * 设备心跳表 MyBatis 映射接口，作用于 `data.db` 的 `device_heartbeats` 表。
 */
interface DeviceHeartbeatMapper {
    /**
     * 按设备公钥查询最近一次心跳运行信息。
     *
     * @param publicKey 规范化后的无填充 Base64URL Ed25519 公钥
     * @return 心跳记录，不存在时返回 `null`
     */
    @Select(
        """
        SELECT public_key, os, arch, agent_version, last_seen_at
        FROM device_heartbeats
        WHERE public_key = #{publicKey}
        """,
    )
    fun findByPublicKey(
        @Param("publicKey") publicKey: String,
    ): DeviceHeartbeatRecord?

    /**
     * 查询全部已上报设备的最近一次心跳运行信息。
     *
     * @return 心跳记录列表
     */
    @Select(
        """
        SELECT public_key, os, arch, agent_version, last_seen_at
        FROM device_heartbeats
        """,
    )
    fun listAll(): List<DeviceHeartbeatRecord>

    /**
     * 插入或更新指定设备的心跳运行信息。
     *
     * @param publicKey 规范化后的 Ed25519 公钥
     * @param os 操作系统名称
     * @param arch CPU 架构
     * @param agentVersion `talon` 版本号
     * @param lastSeenAt 心跳时间（Unix 秒）
     */
    @Insert(
        """
        INSERT INTO device_heartbeats (public_key, os, arch, agent_version, last_seen_at)
        VALUES (#{publicKey}, #{os}, #{arch}, #{agentVersion}, #{lastSeenAt})
        ON CONFLICT(public_key) DO UPDATE SET
            os = excluded.os,
            arch = excluded.arch,
            agent_version = excluded.agent_version,
            last_seen_at = excluded.last_seen_at
        """,
    )
    fun upsert(
        @Param("publicKey") publicKey: String,
        @Param("os") os: String,
        @Param("arch") arch: String,
        @Param("agentVersion") agentVersion: String,
        @Param("lastSeenAt") lastSeenAt: Long,
    )
}
