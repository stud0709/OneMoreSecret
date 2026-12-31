package com.onemoresecret.remote

import kotlinx.serialization.json.*
import com.onemoresecret.nostr.NostrCrypto
import org.onemoresecret.protocol.RemoteManagement
import org.onemoresecret.protocol.NostrTransport
import java.text.DateFormat
import java.util.Date
import java.util.UUID

internal fun RemoteManagementClient.Entry.displayStatus(): String {
    // Older entries persisted the revision as part of the confirmation label.
    if (status != "Confirmed" && !status.startsWith("Confirmed · revision ")) return status
    if (confirmedAtSeconds == 0L) return "Confirmed"
    val localTime = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    return "Confirmed · ${localTime.format(Date(confirmedAtSeconds * 1000))}"
}

/** Only called after verifying the companion signature and management AEAD. */
internal fun mergeManagementState(e: RemoteManagementClient.Entry, message: JsonObject, createdAt: Long = 0): RemoteManagementClient.Entry? {
    if (message["v"]?.jsonPrimitive?.int != 1 || message["type"]?.jsonPrimitive?.content != "remote_management_state" || message["action_id"]?.jsonPrimitive?.content != e.id) return null
    val revision = message["revision"]?.jsonPrimitive?.long ?: return null
    if (revision < e.revision || revision < 0) return null
    val deleted = message["deleted"]?.jsonPrimitive?.boolean ?: return null
    val enabled = message["enabled"]?.jsonPrimitive?.boolean ?: return null
    if (deleted && enabled || e.deleted && !deleted) return null
    if (e.confirmed && revision == e.revision && (deleted != e.deleted || enabled != e.enabled)) return null
    val operation = message["operation_id"]?.jsonPrimitive?.content ?: ""
    val ownOperation = e.pending?.tags?.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1)?.substringAfterLast(':')
    val matched = ownOperation != null && operation == ownOperation
    val superseded = e.pending != null && revision > e.revision
    val conflict = matched && message["status"]?.jsonPrimitive?.content == "conflict"
    val clear = matched || superseded || deleted
    val status = when {
        conflict || (superseded && !matched && !deleted) -> "State changed elsewhere — review and retry"
        deleted -> "Revoked by companion"
        clear || e.pending == null -> "Confirmed"
        else -> e.status
    }
    // Relays may deliver the same revision out of order.
    val confirmedAt = if (revision == e.revision) maxOf(e.confirmedAtSeconds, createdAt) else createdAt
    return e.copy(revision = revision, enabled = enabled, deleted = deleted, confirmed = true,
        confirmedAtSeconds = confirmedAt,
        pending = if (clear) null else e.pending, change = if (clear) "" else e.change, status = status)
}

/** Called only while an authenticated credential bundle is open. The result contains no reusable trigger key. */
internal fun prepareManagementCommand(e: RemoteManagementClient.Entry, c: RemoteCredential, change: String, now: Long): RemoteManagementClient.Entry {
    val operation = UUID.randomUUID().toString()
    require(e.id == c.id && e.topic == c.topic && e.receiver == c.receiver && !e.deleted) { "Mismatched or revoked management identity" }
    RemoteManagement.validateCommand(c.id, operation, change, e.revision)
    val payload = buildJsonObject {
        put("v", 1); put("type", "remote_management_command"); put("action_id", c.id)
        put("operation_id", operation); put("change", change); put("expected_revision", e.revision)
    }
    val signer = decode(c.senderKey); val key = decode(e.key)
    return try {
        val author = NostrCrypto.bytesToHex(NostrCrypto.getXOnlyPublicKey(signer))
        val content = encode(NostrTransport.encrypt(payload.toString().toByteArray(), key, e.topic, author, now))
        val event = NostrCrypto.signEvent(signer, now, RemoteManagement.KIND,
            listOf(listOf("t", e.topic), listOf("d", "${e.topic}:command:$operation"),
                listOf("expiration", (now + RemoteManagement.RETENTION_SECONDS).toString())), content)
        e.copy(pending = event, change = change, status = "$change pending — waiting for companion")
    } finally { signer.fill(0); key.fill(0) }
}
