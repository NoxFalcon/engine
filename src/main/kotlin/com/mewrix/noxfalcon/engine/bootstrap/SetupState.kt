package com.mewrix.noxfalcon.engine.bootstrap

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 模块引导初始化检查契约，各需要引导配置的模块实现该接口声明就绪条件。
 */
interface SetupRequirement {
    /** 模块唯一标识（如 `database`、`admin`）。 */
    val id: String

    /** 引导步骤排序值，数值越小越靠前。 */
    val order: Int
        get() = 0

    /**
     * 检查当前模块是否已完成初始化。
     *
     * @return 已满足初始化条件返回 `true`
     */
    fun isSatisfied(): Boolean
}

/**
 * 聚合后的系统初始化状态快照。
 *
 * @property ready 所有必需模块均已就绪时为 `true`
 * @property completed 已完成初始化的模块标识列表
 * @property pending 尚待初始化的模块标识列表
 */
data class SetupStatus(
    val ready: Boolean,
    val completed: List<String>,
    val pending: List<String>,
)

/**
 * 聚合所有模块的初始化检查项，统一评估系统是否进入就绪状态。
 */
@Component
class SetupState(
    requirements: List<SetupRequirement>,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val orderedRequirements: List<SetupRequirement> = validateAndSort(requirements)

    init {
        val current = status()
        if (current.ready) {
            log.info("Engine setup check passed")
        } else {
            log.info("Engine setup required, pending modules: {}", current.pending)
        }
    }

    /**
     * 评估并返回当前所有模块的聚合初始化状态。
     *
     * @return 包含总体就绪标志及已完成/待完成模块列表的状态快照
     */
    fun status(): SetupStatus {
        val completed = mutableListOf<String>()
        val pending = mutableListOf<String>()

        for (requirement in orderedRequirements) {
            if (requirement.isSatisfied()) {
                completed.add(requirement.id)
            } else {
                pending.add(requirement.id)
            }
        }

        return SetupStatus(
            ready = pending.isEmpty(),
            completed = completed,
            pending = pending,
        )
    }

    /**
     * 判断系统是否已满足全部初始化条件。
     *
     * @return 所有模块均就绪返回 `true`
     */
    fun isReady(): Boolean = status().ready

    /**
     * 校验检查项标识非空且不重复，并按引导顺序排序。
     *
     * @param requirements 容器中注册的所有检查项
     * @return 校验并排序后的检查项列表
     */
    private fun validateAndSort(requirements: List<SetupRequirement>): List<SetupRequirement> {
        val seen = HashSet<String>(requirements.size)
        for (requirement in requirements) {
            require(requirement.id.isNotBlank()) {
                "Setup requirement id must not be blank"
            }
            // 防止不同模块声明相同标识导致状态覆盖或前端步骤冲突
            require(seen.add(requirement.id)) {
                "Duplicate setup requirement id: ${requirement.id}"
            }
        }

        return requirements.sortedWith(compareBy<SetupRequirement> { it.order }.thenBy { it.id })
    }
}
