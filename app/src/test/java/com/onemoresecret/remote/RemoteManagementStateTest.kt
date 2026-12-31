package com.onemoresecret.remote

import com.onemoresecret.OmsJson
import com.onemoresecret.nostr.NostrEvent
import com.onemoresecret.nostr.NostrCrypto
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.onemoresecret.protocol.RemoteManagement

class RemoteManagementStateTest {
    private val id = "ba4a6006-b09f-4f2c-9a7a-f626a72fc845"
    private val operation = "33333333-3333-4333-8333-333333333333"
    private fun entry() = RemoteManagementClient.Entry(id,"1".repeat(64),listOf("wss://relay.example"),"2".repeat(64),"view-only-key")
    private fun state(revision: Long, enabled: Boolean, deleted: Boolean = false, op: String = "", status: String = "snapshot") = buildJsonObject {
        put("v",1);put("type","remote_management_state");put("action_id",id);put("revision",revision)
        put("enabled",enabled);put("deleted",deleted);put("operation_id",op);put("status",status)
    }
    private fun pending() = entry().copy(pending = NostrEvent("event","sender",1000,30078,
        listOf(listOf("d","topic:command:$operation")),"encrypted-command","signature"),change="disable",status="disable pending")
    @Test fun legacyConfirmationHidesRevisionUntilTimestampIsKnown() {
        val saved = entry().copy(confirmed = true, status = "Confirmed · revision 0")
        val legacy = JsonObject(OmsJson.JSON.encodeToJsonElement(saved).jsonObject - "confirmedAtSeconds")
        val restored = OmsJson.decode<RemoteManagementClient.Entry>(legacy.toString())
        assertEquals("Confirmed", restored.displayStatus())
        assertEquals("disable pending", pending().displayStatus())
    }
    @Test fun confirmationUsesNewestSignedTimeForCurrentRevisionAcrossRestarts() {
        val initial = requireNotNull(mergeManagementState(entry(), state(0, true), 1000))
        val newer = requireNotNull(mergeManagementState(initial, state(0, true), 2000))
        val restored = OmsJson.decode<RemoteManagementClient.Entry>(OmsJson.encode(newer))
        assertEquals(2000L, restored.confirmedAtSeconds)
        assertTrue(restored.displayStatus().startsWith("Confirmed · "))
        assertFalse(restored.displayStatus().contains("revision"))
        assertEquals(restored, mergeManagementState(restored, state(0, true), 1500))
        val disabled = requireNotNull(mergeManagementState(restored, state(1, false), 1900))
        assertEquals(1900L, disabled.confirmedAtSeconds)
    }
    @Test fun delayedSnapshotDisablesAndLaterRevisionReenables() {
        val disabled=requireNotNull(mergeManagementState(entry(),state(1,false)))
        assertFalse(disabled.enabled);assertTrue(disabled.confirmed)
        val enabled=requireNotNull(mergeManagementState(disabled,state(2,true)))
        assertTrue(enabled.enabled);assertNull(mergeManagementState(enabled,state(1,false)))
    }
    @Test fun pendingCommandSurvivesOldSnapshotButMatchingAcknowledgmentClearsIt() {
        val old=requireNotNull(mergeManagementState(pending(),state(0,true)))
        assertNotNull(old.pending);assertEquals("disable pending",old.status)
        val acknowledged=requireNotNull(mergeManagementState(old,state(1,false,op=operation,status="applied")))
        assertNull(acknowledged.pending);assertFalse(acknowledged.enabled);assertTrue(acknowledged.status.startsWith("Confirmed"))
    }
    @Test fun conflictingChangeIsNotSilentlyRetriedAndRevocationCannotBeReversed() {
        val conflict=requireNotNull(mergeManagementState(pending(),state(1,false,op=operation,status="conflict")))
        assertNull(conflict.pending);assertTrue(conflict.status.contains("retry"))
        val superseded=requireNotNull(mergeManagementState(pending(),state(1,true,op="elsewhere")))
        assertNull(superseded.pending);assertTrue(superseded.status.contains("elsewhere"))
        val deleted=requireNotNull(mergeManagementState(superseded,state(2,false,true)))
        assertTrue(deleted.deleted);assertNull(mergeManagementState(deleted,state(3,true)))
        assertNull(mergeManagementState(deleted,state(1,false)))
    }
    @Test fun sameRevisionCannotContradictConfirmedStateAndWrongTargetIsIgnored() {
        val confirmed=requireNotNull(mergeManagementState(entry(),state(2,false)))
        assertNull(mergeManagementState(confirmed,state(2,true)))
        assertNull(mergeManagementState(entry(),state(1,true,true)))
        assertNull(mergeManagementState(entry(),JsonObject(state(1,false)+("action_id" to JsonPrimitive("other")))))
    }
    @Test fun restartRetainsPendingSignedOperationWithoutAnyTriggerSecret() {
        val saved=OmsJson.encode(pending())
        val restored=OmsJson.decode<RemoteManagementClient.Entry>(saved)
        assertEquals(pending(),restored)
        assertFalse(saved.contains("senderKey"));assertFalse(saved.contains("capsule"));assertFalse(saved.contains("psk"))
        assertNull(requireNotNull(mergeManagementState(restored,state(1,false,op=operation,status="applied"))).pending)
    }
    @Test fun preparedCommandUsesPinnedIdentityDerivedKeyAndExpectedRevisionWithoutPersistingTriggerKeys() {
        val psk=ByteArray(32){it.toByte()}
        val c=RemoteCredential(id,"Camera","Computer","1".repeat(64),"2".repeat(64),listOf("wss://relay.example"),
            encode(psk),encode(NostrCrypto.generatePrivateKey()),"digest","capsule")
        val e=entry().copy(key=encode(RemoteManagement.key(psk,id)),revision=4)
        val result=prepareManagementCommand(e,c,"delete",2000)
        val event=requireNotNull(result.pending)
        assertTrue(NostrCrypto.verifyEvent(event));assertEquals(30078,event.kind)
        assertEquals(NostrCrypto.bytesToHex(NostrCrypto.getXOnlyPublicKey(decode(c.senderKey))),event.pubkey)
        val plain=RemoteManagement.decrypt(decode(event.content),decode(e.key),e.topic,event.pubkey,event.createdAt,2001)
        val json=Json.parseToJsonElement(String(plain)).jsonObject
        assertEquals(4,json["expected_revision"]!!.jsonPrimitive.long);assertEquals("delete",json["change"]!!.jsonPrimitive.content)
        assertEquals(e.id,json["action_id"]!!.jsonPrimitive.content)
        val persisted=OmsJson.encode(result)
        assertFalse(persisted.contains(c.senderKey));assertFalse(persisted.contains(c.psk));assertFalse(persisted.contains(c.capsule))
        assertThrows(IllegalArgumentException::class.java){prepareManagementCommand(e,c,"execute",2000)}
        assertThrows(IllegalArgumentException::class.java){prepareManagementCommand(e.copy(deleted=true),c,"enable",2000)}
    }
}
