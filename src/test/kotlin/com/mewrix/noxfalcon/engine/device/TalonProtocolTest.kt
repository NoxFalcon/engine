package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.protocol.talon.v1.TalonFrame
import com.mewrix.noxfalcon.protocol.talon.v1.heartbeat
import com.mewrix.noxfalcon.protocol.talon.v1.talonFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TalonProtocolTest {
    @Test
    fun `serializes and parses generated talon v1 protobuf frame`() {
        val frame =
            talonFrame {
                protocolVersion = 1
                id = "frame-1"
                timestamp = 1797172800L
                heartbeat =
                    heartbeat {
                        os = "linux"
                        arch = "amd64"
                        agentVersion = "0.1.0"
                    }
            }

        val parsed = TalonFrame.parseFrom(frame.toByteArray())
        assertEquals(1, parsed.protocolVersion)
        assertEquals("frame-1", parsed.id)
        assertTrue(parsed.hasHeartbeat())
        assertEquals("linux", parsed.heartbeat.os)
        assertEquals("amd64", parsed.heartbeat.arch)
        assertEquals("0.1.0", parsed.heartbeat.agentVersion)
    }
}
