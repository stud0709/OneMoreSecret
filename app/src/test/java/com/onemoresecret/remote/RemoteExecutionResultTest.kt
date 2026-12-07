package com.onemoresecret.remote

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class RemoteExecutionResultTest {
    private fun fixture()=Json.parseToJsonElement(Files.readString(Path.of(System.getProperty("oms.fixtures")).resolveSibling("remote-attachment-v1.json"))).jsonObject
    @Test fun decryptsIndependentNodeFixtureAndAuthenticatesEveryAttachmentField() {
        val fixture=fixture();val execution=fixture["execution"]!!.jsonPrimitive.content
        val attachment=RemoteResultAttachment.parse(fixture["attachment"]!!.jsonObject)
        val encrypted=decode(fixture["encrypted"]!!.jsonPrimitive.content)
        assertArrayEquals(decode(fixture["plain"]!!.jsonPrimitive.content),attachment.decrypt(execution,encrypted))
        assertThrows(Exception::class.java){attachment.copy(name="Another.jpg").decrypt(execution,encrypted)}
        assertThrows(Exception::class.java){attachment.decrypt("33333333-3333-4333-8333-333333333333",encrypted)}
        val tampered=encrypted.clone();tampered[0]=(tampered[0].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java){attachment.decrypt(execution,tampered)}
        assertThrows(IllegalArgumentException::class.java){attachment.decrypt(execution,encrypted+byteArrayOf(0))}
    }
    @Test fun parsesMultipleAttachmentsTextTruncationAndLegacyStatusOnlyResults() {
        val fixture=fixture();val a=fixture["attachment"]!!.jsonObject;val execution=fixture["execution"]!!.jsonPrimitive.content
        val second=JsonObject(a+mapOf("id" to JsonPrimitive("33333333-3333-4333-8333-333333333333"),"name" to JsonPrimitive("Back door.jpg")))
        val json=buildJsonObject{
            put("status","exit:0");put("output_version",1);put("stdout","Captured");put("stderr","diagnostic");put("stdout_truncated",true)
            put("attachments",JsonArray(listOf(a,second)));put("attachment_errors",JsonArray(listOf(JsonPrimitive("Third file retained"))))
        }
        val result=RemoteExecutionResult.parse(execution,"Camera",json)
        assertEquals(2,result.attachments.size);assertEquals("Front door.jpg",result.attachments[0].name);assertTrue(result.stdoutTruncated)
        assertEquals("diagnostic",result.stderr);assertEquals(1,result.attachmentErrors.size)
        assertTrue(RemoteExecutionResult.parse(execution,"Old client",buildJsonObject{put("status","exit:0")}).attachments.isEmpty())
    }
    @Test fun rejectsUnsafeNamesUrlsAlgorithmsAndExcessAttachments() {
        val fixture=fixture();val original=fixture["attachment"]!!.jsonObject
        for((field,value) in listOf("name" to "../camera.jpg","url" to "http://files.example/a","url" to "https://user:pass@files.example/a","algorithm" to "unknown","key" to "bad","mimetype" to "image/jpeg\ntext/html")) {
            assertThrows(Exception::class.java){RemoteResultAttachment.parse(JsonObject(original+(field to JsonPrimitive(value))))}
        }
        assertThrows(Exception::class.java){RemoteExecutionResult.parse("id","Job",buildJsonObject{put("status","exit:0");put("attachments",JsonArray(List(5){original}))})}
        assertThrows(Exception::class.java){RemoteExecutionResult.parse("id","Job",buildJsonObject{put("status","exit:0");put("attachments",JsonArray(List(2){original}))})}
        assertThrows(Exception::class.java){RemoteExecutionResult.parse("id","Job",buildJsonObject{put("status","exit:0");put("stdout","x".repeat(9000))})}
    }
}
