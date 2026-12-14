package com.mewrix.noxfalcon.engine.device

import com.mewrix.noxfalcon.protocol.talon.v1.TalonFrame
import com.mewrix.noxfalcon.protocol.talon.v1.executeShellRequest
import com.mewrix.noxfalcon.protocol.talon.v1.executeShellResult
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

    @Test
    fun `serializes and parses execute shell request and result frames`() {
        val reqFrame =
            talonFrame {
                protocolVersion = 1
                id = "req-1"
                timestamp = 1797172800L
                executeShellRequest =
                    executeShellRequest {
                        taskId = "task-1"
                        script = "echo hello"
                        timeoutSeconds = 30
                    }
            }

        val parsedReq = TalonFrame.parseFrom(reqFrame.toByteArray())
        assertTrue(parsedReq.hasExecuteShellRequest())
        assertEquals("task-1", parsedReq.executeShellRequest.taskId)
        assertEquals("echo hello", parsedReq.executeShellRequest.script)
        assertEquals(30, parsedReq.executeShellRequest.timeoutSeconds)

        val resFrame =
            talonFrame {
                protocolVersion = 1
                id = "res-1"
                timestamp = 1797172805L
                executeShellResult =
                    executeShellResult {
                        taskId = "task-1"
                        exitCode = 0
                        stdout = "hello\n"
                        stderr = ""
                        error = ""
                        finishedAt = 1797172805L
                    }
            }

        val parsedRes = TalonFrame.parseFrom(resFrame.toByteArray())
        assertTrue(parsedRes.hasExecuteShellResult())
        assertEquals("task-1", parsedRes.executeShellResult.taskId)
        assertEquals(0, parsedRes.executeShellResult.exitCode)
        assertEquals("hello\n", parsedRes.executeShellResult.stdout)
    }
}
