package com.onemoresecret.remote

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.onemoresecret.protocol.OmsProtocol
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RemoteActionRepositoryTest {
    @Test fun pinOnlyBundleRoundTripsOnAndroidAndAuthenticatesMetadata() {
        val repository = RemoteActionRepository(InstrumentationRegistry.getInstrumentation().targetContext)
        val credential = RemoteCredential(UUID.randomUUID().toString(), "Test action", "Emulator", "a".repeat(64),
            "b".repeat(64), listOf("wss://relay.example.com"), encode(OmsProtocol.random(32)),
            encode(OmsProtocol.random(32)), encode(OmsProtocol.random(32)), encode(OmsProtocol.random(256)))
        val binding = repository.save("Storage test", BindingKind.ACTION_PIN, false, "79136712", listOf(credential))
        try {
            assertEquals(listOf(credential), repository.openWithoutFingerprint(binding))
            assertTrue(binding.matches("79136712")); assertFalse(binding.matches("79136713"))
            assertThrows(Exception::class.java) { repository.openWithoutFingerprint(binding.copy(name = "Altered")) }
            assertThrows(IllegalArgumentException::class.java) { repository.openWithoutFingerprint(binding.copy(fingerprint = true)) }
            assertThrows(IllegalArgumentException::class.java) {
                repository.save("Panic test", BindingKind.PANIC, true, "", listOf(credential))
            }
        } finally { repository.delete(binding) }
    }
}
