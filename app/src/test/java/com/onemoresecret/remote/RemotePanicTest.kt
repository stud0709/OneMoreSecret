package com.onemoresecret.remote

import org.junit.Assert.*
import org.junit.Test

class RemotePanicTest {
    @Test fun preparesAllDestinationsBeforeWipeAndSendsAfterwards() {
        val order = mutableListOf<String>()
        RemotePanic.run(prepare = { order += "prepare"; listOf("machine-a", "machine-b") },
            wipe = { order += "wipe" }, send = { order += it })
        assertEquals(listOf("prepare", "wipe", "machine-a", "machine-b"), order)
    }
    @Test fun preparationFailureDoesNotPreventLocalWipe() {
        var wiped = false
        RemotePanic.run<String>(prepare = { error("Unavailable credentials") }, wipe = { wiped = true }, send = { assertTrue(it.isEmpty()) })
        assertTrue(wiped)
    }
    @Test fun preparedMessagesAreSentEvenIfLocalCleanupThrows() {
        var sent = false
        assertThrows(IllegalStateException::class.java) {
            RemotePanic.run(prepare = { listOf("message") }, wipe = { error("Cleanup error") }, send = { sent = true })
        }
        assertTrue(sent)
    }
}
