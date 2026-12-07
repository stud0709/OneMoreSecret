package com.onemoresecret.remote

import com.onemoresecret.nostr.NostrCrypto
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.onemoresecret.protocol.NostrTransport
import org.onemoresecret.protocol.OmsProtocol
import java.util.UUID

class RemoteTriggerDispatcherTest {
    @Test fun fanoutPreparesIndependentSignedMessagesAndExecutionScopedReplyKeys() {
        val credentials = (1..2).map { n ->
            RemoteCredential(UUID.randomUUID().toString(), "Action $n", "Computer $n", n.toString().repeat(64),
                "a".repeat(64), listOf("wss://relay.example.com"), encode(OmsProtocol.random(32)),
                encode(NostrCrypto.generatePrivateKey()), encode(OmsProtocol.random(32)), encode(OmsProtocol.random(256)))
        }
        val prepared = RemoteTriggerDispatcher.prepare(credentials)
        assertEquals(2, prepared.size); assertNotEquals(prepared[0].execution, prepared[1].execution)
        assertFalse(prepared[0].replyKey.contentEquals(prepared[1].replyKey))
        for ((c, p) in credentials.zip(prepared)) {
            assertTrue(NostrCrypto.verifyEvent(p.event)); assertEquals(c.topic, p.topic)
            val json = Json.parseToJsonElement(String(NostrTransport.decrypt(decode(p.event.content), decode(c.psk),
                c.topic, p.event.pubkey, p.event.createdAt, p.event.createdAt))).jsonObject
            assertEquals(c.id, json["action_id"]!!.jsonPrimitive.content)
            assertEquals(c.capsule, json["capsule"]!!.jsonPrimitive.content)
            assertEquals(encode(p.replyKey), json["reply_key"]!!.jsonPrimitive.content)
            assertEquals(p.event.createdAt + 45, json["expires_at"]!!.jsonPrimitive.long)
            assertFalse(p.event.content.contains(c.senderKey))
        }
    }
}
