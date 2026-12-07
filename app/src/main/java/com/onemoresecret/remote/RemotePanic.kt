package com.onemoresecret.remote

/** Remote preparation/delivery must never prevent the local panic procedure. */
object RemotePanic {
    fun <T> run(prepare: () -> List<T>, wipe: () -> Unit, send: (List<T>) -> Unit) {
        val messages = try { prepare() } catch (_: Exception) { emptyList() }
        try { wipe() } finally { send(messages) }
    }
}
