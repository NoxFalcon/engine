package com.mewrix.noxfalcon.engine.bootstrap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SetupStateTest {
    @Test
    fun `aggregates module readiness in order`() {
        val db = requirement(id = "database", order = 1, satisfied = false)
        val admin = requirement(id = "admin", order = 2, satisfied = true)
        val security = requirement(id = "security", order = 3, satisfied = false)

        val state = SetupState(listOf(security, admin, db))
        val status = state.status()

        assertFalse(status.ready)
        assertEquals(listOf("admin"), status.completed)
        assertEquals(listOf("database", "security"), status.pending)
    }

    @Test
    fun `reports ready when all requirements are satisfied`() {
        var dbReady = false
        val state = SetupState(listOf(SetupRequirementStub("database", 1) { dbReady }))

        assertFalse(state.isReady())
        dbReady = true
        assertTrue(state.isReady())
    }

    @Test
    fun `rejects duplicate or blank requirement ids`() {
        assertThrows(IllegalArgumentException::class.java) {
            SetupState(listOf(requirement(" ", 0, true)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SetupState(listOf(requirement("database", 1, true), requirement("database", 2, false)))
        }
    }

    private fun requirement(
        id: String,
        order: Int,
        satisfied: Boolean,
    ): SetupRequirement = SetupRequirementStub(id, order) { satisfied }

    private class SetupRequirementStub(
        override val id: String,
        override val order: Int,
        private val check: () -> Boolean,
    ) : SetupRequirement {
        override fun isSatisfied(): Boolean = check()
    }
}
