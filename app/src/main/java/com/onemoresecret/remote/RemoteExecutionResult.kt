package com.onemoresecret.remote

import kotlinx.serialization.json.*
import org.onemoresecret.protocol.RemoteAttachment
import org.onemoresecret.protocol.RemoteExecution
import javax.crypto.Cipher

data class RemoteResultAttachment(
    val id: String, val name: String, val mimetype: String, val size: Long, val url: String,
    val sha256: String, val key: String, val nonce: String
) {
    fun decrypt(execution: String, encrypted: ByteArray): ByteArray {
        require(encrypted.size.toLong() == size + 16 && RemoteAttachment.sha256(encrypted) == sha256) { "Attachment integrity check failed" }
        val rawKey = decode(key)
        return try { RemoteAttachment.crypt(Cipher.DECRYPT_MODE, encrypted, rawKey, decode(nonce), execution, id, name, mimetype, size) }
        finally { rawKey.fill(0) }
    }
    companion object {
        fun parse(json: JsonObject): RemoteResultAttachment {
            fun value(name: String) = requireNotNull(json[name]).jsonPrimitive.content
            val id = value("id"); require(RemoteExecution.validId(id))
            val name = RemoteAttachment.name(value("name")); val mime = RemoteAttachment.mime(value("mimetype"))
            val size = value("size").toLong(); require(size in 0..RemoteAttachment.MAX_BYTES.toLong())
            val url = value("url"); RemoteAttachment.url(url)
            val sha = value("sha256"); require(sha.matches(Regex("[0-9a-f]{64}")))
            val key = value("key"); val nonce = value("nonce")
            val rawKey=decode(key)
            try { require(key.length <= 44 && nonce.length <= 16 && rawKey.size == 32 && decode(nonce).size == 12) }
            finally { rawKey.fill(0) }
            require(value("algorithm") == "aes-256-gcm-v1")
            return RemoteResultAttachment(id, name, mime, size, url, sha, key, nonce)
        }
    }
}

data class RemoteExecutionResult(
    val execution: String, val label: String, val status: String,
    val stdout: String = "", val stderr: String = "", val stdoutTruncated: Boolean = false, val stderrTruncated: Boolean = false,
    val attachments: List<RemoteResultAttachment> = emptyList(), val attachmentErrors: List<String> = emptyList()
) {
    companion object {
        fun parse(execution: String, label: String, json: JsonObject): RemoteExecutionResult {
            val status = requireNotNull(json["status"]).jsonPrimitive.content
            require(status in listOf("accepted", "busy", "timed_out", "failed", "uncertain") || status.matches(Regex("exit:-?[0-9]{1,11}")))
            val version = json["output_version"]?.jsonPrimitive?.int
            require(version == null || version == 1)
            val stdout = json["stdout"]?.jsonPrimitive?.content ?: ""
            val stderr = json["stderr"]?.jsonPrimitive?.content ?: ""
            require(stdout.toByteArray().size <= 8192 && stderr.toByteArray().size <= 8192)
            val items = json["attachments"]?.jsonArray ?: JsonArray(emptyList())
            require(items.size <= RemoteAttachment.MAX_COUNT)
            val attachments = items.map { RemoteResultAttachment.parse(it.jsonObject) }
            require(attachments.map { it.id }.distinct().size == attachments.size)
            val errors = json["attachment_errors"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
            require(errors.size <= 12 && errors.all { it.length <= 256 })
            return RemoteExecutionResult(execution,label,status,stdout,stderr,
                json["stdout_truncated"]?.jsonPrimitive?.boolean ?: false,
                json["stderr_truncated"]?.jsonPrimitive?.boolean ?: false,attachments,errors)
        }
    }
}
