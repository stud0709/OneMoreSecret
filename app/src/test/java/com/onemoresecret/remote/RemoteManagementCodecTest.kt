package com.onemoresecret.remote

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.onemoresecret.protocol.NostrTransport
import org.onemoresecret.protocol.RemoteManagement
import java.nio.file.Files
import java.nio.file.Path

class RemoteManagementCodecTest {
    @Test fun independentHkdfAndAeadFixtureMatchesAndExecutionFreshnessIsUnchanged() {
        val f=Json.parseToJsonElement(Files.readString(Path.of(System.getProperty("oms.fixtures")).resolveSibling("remote-management-v1.json"))).jsonObject
        fun text(name:String)=f[name]!!.jsonPrimitive.content
        val key=RemoteManagement.key(decode(text("psk")),text("action"))
        assertEquals(text("key"),key.joinToString(""){"%02x".format(it)})
        assertFalse(key.contentEquals(decode(text("psk"))))
        assertFalse(key.contentEquals(RemoteManagement.key(decode(text("psk")),"33333333-3333-4333-8333-333333333333")))
        val created=f["created_at"]!!.jsonPrimitive.long
        val packet=decode(text("encrypted"))
        assertEquals(text("plain"),String(RemoteManagement.decrypt(packet,key,text("topic"),text("author"),created,created+86400)))
        assertThrows(IllegalArgumentException::class.java){NostrTransport.decrypt(packet,key,text("topic"),text("author"),created,created+86400)}
        assertThrows(IllegalArgumentException::class.java){RemoteManagement.decrypt(packet,key,text("topic"),text("author"),created,created+RemoteManagement.RETENTION_SECONDS+1)}
        assertThrows(IllegalArgumentException::class.java){RemoteManagement.decrypt(packet,key,"3".repeat(64),text("author"),created,created)}
        assertThrows(IllegalArgumentException::class.java){RemoteManagement.decrypt(packet,decode(text("psk")),text("topic"),text("author"),created,created)}
    }
}
