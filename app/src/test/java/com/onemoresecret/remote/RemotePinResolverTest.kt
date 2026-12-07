package com.onemoresecret.remote

import org.junit.Assert.*
import org.junit.Test

class RemotePinResolverTest {
    private val salt = ByteArray(16) { it.toByte() }
    private fun action() = RemoteBinding(name = "Both computers", kind = BindingKind.ACTION_PIN, fingerprint = true,
        pinSalt = encode(salt), pinHash = encode(pinDigest("1221", salt)),
        actions = listOf(ActionLabel("a", "Lock", "Computer A"), ActionLabel("b", "Lock", "Computer B")),
        wrappedKey = "", iv = "", ciphertext = "")
    @Test fun actionPinLeavesUnlockToSeparateOutcomeAndRetainsEveryDestination() {
        val result = RemotePinResolver.resolve("1221", "1234", "9999", listOf(action()))
        assertEquals(RemotePinResolver.Outcome.ACTION, result.outcome)
        assertEquals(2, result.binding!!.actions.size)
        assertTrue(result.binding.fingerprint)
    }
    @Test fun normalPinCanHaveRemoteActions() {
        val binding = action().copy(kind = BindingKind.NORMAL_UNLOCK)
        val result = RemotePinResolver.resolve("1234", "1234", "9999", listOf(binding))
        assertEquals(RemotePinResolver.Outcome.UNLOCK, result.outcome); assertEquals(binding, result.binding)
    }
    @Test fun panicIsOneProcedureAndDisabledActionDoesNotMatch() {
        assertEquals(RemotePinResolver.Outcome.PANIC, RemotePinResolver.resolve("9999", "1234", "9999", listOf(action())).outcome)
        assertEquals(RemotePinResolver.Outcome.INCORRECT, RemotePinResolver.resolve("1221", "1234", "9999", listOf(action().copy(enabled = false))).outcome)
        assertEquals(RemotePinResolver.Outcome.INCORRECT, RemotePinResolver.resolve("", null, null, emptyList()).outcome)
    }
    @Test fun actionPinWorksWithoutWorkspacePinProtection() {
        val binding = action()
        val result = RemotePinResolver.resolve("1221", null, null, listOf(binding))
        assertEquals(RemotePinResolver.Outcome.ACTION, result.outcome)
        assertEquals(binding, result.binding)
        assertEquals(RemotePinResolver.Outcome.INCORRECT, RemotePinResolver.resolve("1234", null, null, listOf(binding)).outcome)
        assertEquals(RemotePinResolver.Outcome.INCORRECT, RemotePinResolver.resolve("9999", null, null, listOf(binding)).outcome)
    }
    @Test fun manualKeypadKeepsNormalUnlockAndPanicPinPrecedence() {
        val normal = action().copy(kind = BindingKind.NORMAL_UNLOCK)
        val disabledAction = action().copy(enabled = false)
        val bindings = listOf(normal, disabledAction)
        assertEquals(normal, RemotePinResolver.resolve("1234", "1234", "9999", bindings).binding)
        assertEquals(RemotePinResolver.Outcome.PANIC, RemotePinResolver.resolve("9999", "1234", "9999", bindings).outcome)
        assertEquals(RemotePinResolver.Outcome.INCORRECT, RemotePinResolver.resolve("1221", "1234", "9999", bindings).outcome)
    }
}
