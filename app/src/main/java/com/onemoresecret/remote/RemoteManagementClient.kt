package com.onemoresecret.remote

import android.content.Context
import android.content.SharedPreferences
import com.onemoresecret.OmsJson
import com.onemoresecret.OmsPreferences
import com.onemoresecret.nostr.NostrCrypto
import com.onemoresecret.nostr.NostrEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import org.onemoresecret.protocol.NostrTransport
import org.onemoresecret.protocol.RemoteManagement
import java.util.concurrent.*

/** Background state reception holds a derived view key, never a reusable trigger signing key. */
object RemoteManagementClient {
    const val PREF = "remote_management_v1"
    @Serializable
    data class Entry(val id: String, val topic: String, val relays: List<String>, val receiver: String,
                     val key: String, val revision: Long = 0, val enabled: Boolean = true,
                     val deleted: Boolean = false, val confirmed: Boolean = false,
                     val pending: NostrEvent? = null, val change: String = "", val status: String = "Waiting for companion state",
                     val confirmedAtSeconds: Long = 0)
    private val entries = linkedMapOf<String, Entry>()
    private lateinit var preferences: SharedPreferences
    private var active = false
    private var generation = 0L
    private val client = OkHttpClient()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var retry: ScheduledFuture<*>? = null
    private val sockets = ConcurrentHashMap<String, WebSocket>()
    private val connecting = ConcurrentHashMap<String, WebSocket>()
    private val mutableChanges = MutableStateFlow(0L)
    val changes = mutableChanges.asStateFlow()

    @Synchronized private fun load(ctx: Context) {
        if (::preferences.isInitialized) return
        val prefs = OmsPreferences.get(ctx.applicationContext)
        val saved: List<Entry> = OmsJson.decode(prefs.getString(PREF, "[]") ?: "[]")
        entries.clear()
        saved.forEach { entries[it.id] = it }
        preferences = prefs
    }
    private fun save() {
        check(preferences.edit().putString(PREF, OmsJson.encode(entries.values.toList())).commit()) { "Could not save management state" }
        mutableChanges.value++
    }
    @Synchronized fun entry(ctx: Context, id: String): Entry? { load(ctx); return entries[id] }
    @Synchronized fun allowed(ctx: Context, id: String): Boolean {
        load(ctx); val e = entries[id] ?: return true // Existing enrollments work until management is initialized.
        return !e.deleted && e.enabled && e.pending == null
    }
    @Synchronized fun register(ctx: Context, credentials: List<RemoteCredential>) {
        load(ctx)
        var changed = false
        credentials.forEach { c ->
            if (entries[c.id] == null) {
                val psk = decode(c.psk)
                try { entries[c.id] = Entry(c.id, c.topic, c.relays, c.receiver, encode(RemoteManagement.key(psk, c.id))) }
                finally { psk.fill(0) }
                changed = true
            }
        }
        if (changed) { save(); if (active) tick() }
    }
    /** Prepare once while the binding is authenticated; retries store only signed, scoped operations. */
    @Synchronized fun change(ctx: Context, credentials: List<RemoteCredential>, change: String) {
        register(ctx, credentials)
        val now = System.currentTimeMillis() / 1000
        val targets = credentials.distinctBy { it.id }.filter { entries[it.id]?.deleted != true }
        require(targets.isNotEmpty()) { "These actions have already been revoked" }
        require(targets.all { entries[it.id]?.pending == null || now > requireNotNull(entries[it.id]?.pending).createdAt + RemoteManagement.RETENTION_SECONDS }) {
            "Wait for the pending change to be confirmed before changing this action again"
        }
        val prepared = targets.map { c -> prepareManagementCommand(requireNotNull(entries[c.id]), c, change, now) }
        prepared.forEach { entries[it.id] = it }; save(); if (active) tick()
    }
    @Synchronized fun start(ctx: Context) {
        load(ctx); if (active) return; active = true
        retry = scheduler.scheduleWithFixedDelay({ synchronized(this) { if (active) runCatching { tick() } } }, 0, 15, TimeUnit.SECONDS)
    }
    @Synchronized fun stop() {
        active = false; generation++; retry?.cancel(false); retry = null
        sockets.values.forEach { it.cancel() }; connecting.values.forEach { it.cancel() }
        sockets.clear(); connecting.clear()
    }
    @Synchronized fun clear(ctx: Context) {
        stop()
        entries.clear()
        preferences = OmsPreferences.get(ctx.applicationContext)
        check(preferences.edit().remove(PREF).commit())
        mutableChanges.value++
    }
    private fun tick() {
        val bound = RemoteActionRepository.readBindings(preferences).flatMap { it.actions }.map { it.id }.toSet()
        val listening = entries.values.filter { !it.deleted && (it.id in bound || it.pending != null) }
        val wanted = listening.flatMap { e -> e.relays.map { e.id + "|" + it } }.toSet()
        sockets.keys.filterNot { it in wanted }.forEach { sockets.remove(it)?.cancel() }
        connecting.keys.filterNot { it in wanted }.forEach { connecting.remove(it)?.cancel() }
        for (e in listening) {
            for (url in e.relays) {
                val socketId = e.id + "|" + url
                if (!sockets.containsKey(socketId) && !connecting.containsKey(socketId)) connect(e, url, socketId)
                else e.pending?.let { event ->
                    if (System.currentTimeMillis()/1000 <= event.createdAt + RemoteManagement.RETENTION_SECONDS)
                        sockets[socketId]?.send(eventMessage(event))
                }
            }
        }
    }
    private fun eventMessage(event: NostrEvent) = JsonArray(listOf(JsonPrimitive("EVENT"), Json.encodeToJsonElement(event))).toString()
    private fun connect(e: Entry, url: String, socketId: String) {
        val currentGeneration = generation
        try {
            val ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = synchronized(this@RemoteManagementClient) {
                    if (!active || currentGeneration != generation || connecting[socketId] !== webSocket) { webSocket.cancel(); return@synchronized }
                    sockets[socketId] = webSocket; connecting.remove(socketId)
                    val filter = buildJsonObject {
                        put("kinds", buildJsonArray { add(RemoteManagement.KIND) }); put("#t", buildJsonArray { add(e.topic) })
                        put("authors", buildJsonArray { add(e.receiver) }); put("since", System.currentTimeMillis()/1000 - RemoteManagement.RETENTION_SECONDS)
                    }
                    webSocket.send(JsonArray(listOf(JsonPrimitive("REQ"), JsonPrimitive("management"), filter)).toString())
                    entries[e.id]?.pending?.let { webSocket.send(eventMessage(it)) }
                    Unit
                }
                override fun onMessage(webSocket: WebSocket, text: String) = synchronized(this@RemoteManagementClient) {
                    if (!active || currentGeneration != generation || text.length > 16384) return@synchronized
                    runCatching {
                        val outer = Json.parseToJsonElement(text).jsonArray
                        if (outer.size != 3 || outer[0].jsonPrimitive.content != "EVENT" || outer[1].jsonPrimitive.content != "management") return@runCatching
                        val event = Json.decodeFromJsonElement<NostrEvent>(outer[2])
                        receive(e.id, event, webSocket)
                    }
                    Unit
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    synchronized(this@RemoteManagementClient) { sockets.remove(socketId, webSocket); connecting.remove(socketId, webSocket) }
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    synchronized(this@RemoteManagementClient) { sockets.remove(socketId, webSocket); connecting.remove(socketId, webSocket) }
                }
            })
            connecting[socketId] = ws
        } catch (_: Exception) { connecting.remove(socketId) }
    }
    private fun receive(id: String, event: NostrEvent, socket: WebSocket) {
        val e = entries[id] ?: return
        if (event.kind != RemoteManagement.KIND || event.pubkey != e.receiver || event.tags.none { it == listOf("t", e.topic) } || !NostrCrypto.verifyEvent(event)) return
        val key = decode(e.key)
        try {
            val message = Json.parseToJsonElement(String(RemoteManagement.decrypt(decode(event.content), key, e.topic, event.pubkey,
                event.createdAt, System.currentTimeMillis()/1000))).jsonObject
            val next = mergeManagementState(e, message, event.createdAt) ?: return
            if (next != e) { entries[id] = next; save() }
            val revision = next.revision
            // A view-key receipt acknowledges delivery only. The random signer cannot authorize commands.
            val signer = NostrCrypto.generatePrivateKey()
            try {
                val now = System.currentTimeMillis()/1000
                val author = NostrCrypto.bytesToHex(NostrCrypto.getXOnlyPublicKey(signer))
                val ack = buildJsonObject { put("v",1); put("type","remote_management_seen"); put("action_id",id); put("revision",revision) }
                val content = encode(NostrTransport.encrypt(ack.toString().toByteArray(),key,e.topic,author,now))
                socket.send(eventMessage(NostrCrypto.signEvent(signer,now,RemoteManagement.KIND,
                    listOf(listOf("t",e.topic),listOf("d","${e.topic}:receipt"),listOf("expiration",(now+3600).toString())),content)))
            } finally { signer.fill(0) }
            if (next.deleted) removeRevokedBindings()
        } finally { key.fill(0) }
    }
    private fun removeRevokedBindings() {
        val bindings = RemoteActionRepository.readBindings(preferences)
        val kept = bindings.filterNot { b -> b.actions.all { entries[it.id]?.deleted == true } }
        if (kept.size != bindings.size) {
            check(preferences.edit().putString(RemoteActionRepository.PROP_BINDINGS, OmsJson.encode(kept)).commit())
            mutableChanges.value++
        }
    }
}
