package com.onemoresecret.remote

import androidx.fragment.app.FragmentActivity
import com.onemoresecret.nostr.NostrCrypto
import com.onemoresecret.nostr.NostrEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import okhttp3.*
import org.onemoresecret.protocol.NostrTransport
import org.onemoresecret.protocol.OmsProtocol
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

/** Owns its sockets independently of MainActivity's temporary pairing. No reusable credentials in prepared messages. */
object RemoteTriggerDispatcher {
    class Prepared(val execution: String, val label: String, val topic: String, val relays: List<String>,
                        val receiver: String, val actionId: String, val event: NostrEvent, val replyKey: ByteArray)
    private val client = OkHttpClient()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private val mutableResults = MutableStateFlow<Map<String, RemoteExecutionResult>>(emptyMap())
    @Volatile private var resultGeneration = 0L
    val results = mutableResults.asStateFlow()
    @Synchronized private fun status(result: RemoteExecutionResult, generation: Long) {
        if (generation != resultGeneration) return
        mutableResults.value = (mutableResults.value + (result.execution to result)).entries.toList().takeLast(100).associate { it.toPair() }
    }
    @Synchronized fun clearResults() { resultGeneration++; mutableResults.value = emptyMap() }

    fun trigger(activity: FragmentActivity, binding: RemoteBinding, onError: (String) -> Unit = {}, onFinished: () -> Unit = {}) {
        RemoteActionRepository(activity).open(activity, binding, { onError(it); onFinished() }) { credentials ->
            try { send(prepare(RemoteActionRepository(activity).activeCredentials(credentials))) } catch (ex: Exception) { onError(ex.message ?: "Cannot prepare remote triggers") }
            finally { onFinished() }
        }
    }
    fun prepare(credentials: List<RemoteCredential>): List<Prepared> = credentials.map { c ->
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis() / 1000
        val replyKey = OmsProtocol.random(32)
        val json = buildJsonObject {
            put("v", 1); put("msg_id", id); put("type", "remote_execute")
            put("execution_id", id); put("action_id", c.id); put("digest", c.digest)
            put("capsule", c.capsule); put("expires_at", now + 45); put("reply_key", encode(replyKey))
        }
        val senderKey = decode(c.senderKey)
        val psk = decode(c.psk)
        try {
            val pubkey = NostrCrypto.bytesToHex(NostrCrypto.getXOnlyPublicKey(senderKey))
            val content = encode(NostrTransport.encrypt(json.toString().toByteArray(), psk, c.topic, pubkey, now))
            Prepared(id, "${c.name} on ${c.machine}", c.topic, c.relays, c.receiver, c.id,
                NostrCrypto.signEvent(senderKey, now, 25000, listOf(listOf("t", c.topic)), content), replyKey)
        } finally { senderKey.fill(0); psk.fill(0) }
    }
    fun send(prepared: List<Prepared>, silent: Boolean = false) { prepared.forEach { Delivery(it, silent).start() } }

    private class Delivery(private val p: Prepared, private val silent: Boolean) {
        private val generation = resultGeneration
        private val closed = AtomicBoolean(false)
        private val accepted = AtomicBoolean(false)
        private val sockets = ConcurrentHashMap<String, WebSocket>()
        private val connecting = ConcurrentHashMap<String, WebSocket>()
        private var retry: ScheduledFuture<*>? = null
        private var deadline: ScheduledFuture<*>? = null
        private val eventMessage = JsonArray(listOf(JsonPrimitive("EVENT"), Json.encodeToJsonElement(p.event))).toString()
        private fun report(text: String) { if (!silent) status(RemoteExecutionResult(p.execution,p.label,text),generation) }
        fun start() {
            report("sending")
            retry = scheduler.scheduleWithFixedDelay(scheduleAtFixedRate@{
                if (closed.get()) return@scheduleAtFixedRate
                if (!accepted.get() && System.currentTimeMillis() / 1000 >= p.event.createdAt + 45) {
                    report("delivery unconfirmed"); close(); return@scheduleAtFixedRate
                }
                for (url in p.relays) {
                    if (!sockets.containsKey(url) && !connecting.containsKey(url)) connect(url)
                    else if (!accepted.get()) sockets[url]?.send(eventMessage)
                }
            }, 0, 3, TimeUnit.SECONDS)
            // After acceptance, we listen for the result; its absence never causes re-execution.
            deadline = scheduler.schedule({ report("result unconfirmed"); close() }, 4215, TimeUnit.SECONDS)
        }
        private fun connect(url: String) {
            try {
                val ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (closed.get()) { webSocket.cancel(); return }
                        sockets[url] = webSocket; connecting.remove(url)
                        val filter = buildJsonObject {
                            put("kinds", buildJsonArray { add(25000) })
                            put("#t", buildJsonArray { add(p.topic) })
                            put("authors", buildJsonArray { add(p.receiver) })
                        }
                        webSocket.send(JsonArray(listOf(JsonPrimitive("REQ"), JsonPrimitive("remote"), filter)).toString())
                        if (!accepted.get()) webSocket.send(eventMessage)
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.length > 16384 || closed.get()) return
                        try {
                            val outer = Json.parseToJsonElement(text).jsonArray
                            if (outer.size != 3 || outer[0].jsonPrimitive.content != "EVENT" || outer[1].jsonPrimitive.content != "remote") return
                            val event = Json.decodeFromJsonElement<NostrEvent>(outer[2])
                            if (event.pubkey != p.receiver || event.kind != 25000 || event.tags.none { it == listOf("t", p.topic) } || !NostrCrypto.verifyEvent(event)) return
                            val json = Json.parseToJsonElement(String(NostrTransport.decrypt(decode(event.content), p.replyKey,
                                p.topic, event.pubkey, event.createdAt, System.currentTimeMillis() / 1000))).jsonObject
                            if (json["v"]?.jsonPrimitive?.int != 1 || json["type"]?.jsonPrimitive?.content != "remote_result"
                                || json["execution_id"]?.jsonPrimitive?.content != p.execution || json["action_id"]?.jsonPrimitive?.content != p.actionId) return
                            val result = json["status"]?.jsonPrimitive?.content ?: return
                            val parsed = RemoteExecutionResult.parse(p.execution,p.label,json)
                            if (!silent) status(parsed,generation)
                            if (result == "busy") return
                            accepted.set(true)
                            if (result != "accepted") close()
                        } catch (_: Exception) { /* Unauthenticated input cannot change delivery state. */ }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        sockets.remove(url, webSocket); connecting.remove(url, webSocket)
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        sockets.remove(url, webSocket); connecting.remove(url, webSocket)
                    }
                })
                connecting[url] = ws
            } catch (_: Exception) { connecting.remove(url) }
        }
        private fun close() {
            if (!closed.compareAndSet(false, true)) return
            retry?.cancel(false); deadline?.cancel(false)
            sockets.values.forEach { it.cancel() }; connecting.values.forEach { it.cancel() }
            sockets.clear(); connecting.clear(); p.replyKey.fill(0)
        }
    }
}
