package com.onemoresecret.remote

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.onemoresecret.OmsFileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID
import java.util.concurrent.TimeUnit

internal object RemoteAttachmentDownload {
    private val client = OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).callTimeout(90,TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    fun fetch(execution: String, attachment: RemoteResultAttachment): ByteArray {
        org.onemoresecret.protocol.RemoteAttachment.url(attachment.url)
        client.newCall(Request.Builder().url(attachment.url).build()).execute().use { response ->
            require(response.code == 200) { "Attachment download failed (HTTP ${response.code})" }
            val body = requireNotNull(response.body); val expected = attachment.size + 16
            require(body.contentLength() == -1L || body.contentLength() == expected) { "Attachment size mismatch" }
            val encrypted = body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream(); val buffer=ByteArray(8192); var total=0L
                while (true) { val count=input.read(buffer); if(count<0)break; total+=count; require(total<=expected) { "Attachment exceeds declared size" }; out.write(buffer,0,count) }
                out.toByteArray()
            }
            return attachment.decrypt(execution,encrypted)
        }
    }
    fun preview(bytes: ByteArray): Bitmap? {
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }; BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        if(bounds.outWidth<=0 || bounds.outHeight<=0) return null
        var sample=1; while(bounds.outWidth/sample>1024 || bounds.outHeight/sample>1024)sample*=2
        return BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply { inSampleSize=sample })
    }
}

@Composable
fun RemoteResultCard(result: RemoteExecutionResult) {
    var expanded by remember(result.execution) { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(result.label,style=MaterialTheme.typography.titleSmall)
            Text(result.status)
            if(result.stdout.isNotEmpty() || result.stderr.isNotEmpty() || result.attachments.isNotEmpty() || result.attachmentErrors.isNotEmpty()
                || result.stdoutTruncated || result.stderrTruncated) {
                TextButton(onClick={expanded=!expanded}) { Text(if(expanded)"Hide output" else "Output and attachments") }
                if(expanded) {
                    if(result.stdout.isNotEmpty() || result.stdoutTruncated) {
                        Text("stdout${if(result.stdoutTruncated) " (truncated)" else ""}",style=MaterialTheme.typography.labelMedium)
                        SelectionContainer { Text(result.stdout) }
                    }
                    if(result.stderr.isNotEmpty() || result.stderrTruncated) {
                        Text("stderr${if(result.stderrTruncated) " (truncated)" else ""}",style=MaterialTheme.typography.labelMedium)
                        SelectionContainer { Text(result.stderr) }
                    }
                    result.attachmentErrors.forEach { Text(it,color=MaterialTheme.colorScheme.error) }
                    result.attachments.forEach { attachment -> key(attachment.id) { AttachmentCard(result.execution,attachment) } }
                }
            }
        }
    }
}

@Composable
private fun AttachmentCard(execution: String, attachment: RemoteResultAttachment) {
    val context=LocalContext.current; val scope=rememberCoroutineScope()
    var bytes by remember { mutableStateOf<ByteArray?>(null) }; var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { bytes?.fill(0) } }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(attachment.mimetype)) { uri ->
        if(uri!=null) bytes?.let { content ->
            scope.launch { try {
                withContext(Dispatchers.IO) { requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(content) } }
            } catch (_:Exception) { error="Could not save attachment" } }
        }
    }
    fun openOrShare(share: Boolean) {
        val content=bytes ?: return
        scope.launch {
            try {
                val file=withContext(Dispatchers.IO) {
                    val file=OmsFileProvider.create(context,UUID.randomUUID().toString()+"-"+attachment.name,false)
                    java.nio.file.Files.write(requireNotNull(file.path),content); file
                }
                val uri=requireNotNull(file.uri).buildUpon().appendQueryParameter("displayName",attachment.name).build()
                val intent=Intent(if(share)Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
                    if(share){type=attachment.mimetype;putExtra(Intent.EXTRA_STREAM,uri);putExtra(Intent.EXTRA_TITLE,attachment.name)}
                    else setDataAndType(uri,attachment.mimetype)
                    clipData=ClipData.newRawUri(attachment.name,uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent,null))
            } catch(_:Exception){Toast.makeText(context,"Could not open or share attachment",Toast.LENGTH_SHORT).show()}
        }
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(attachment.name,style=MaterialTheme.typography.titleSmall); Text("${attachment.mimetype} · ${attachment.size} bytes")
            if(bytes==null) {
                Button(enabled=!busy,onClick={
                    busy=true; error=""
                    scope.launch {
                        try {
                            val content=withContext(Dispatchers.IO) { RemoteAttachmentDownload.fetch(execution,attachment) }
                            bytes=content
                            if(attachment.mimetype.startsWith("image/")) bitmap=withContext(Dispatchers.IO) { RemoteAttachmentDownload.preview(content) }
                        } catch(ex:kotlinx.coroutines.CancellationException) { throw ex }
                        catch(_:Exception) { error="Could not download or authenticate attachment. You can retry." }
                        finally { busy=false }
                    }
                }) { Text(if(busy)"Downloading…" else if(attachment.mimetype.startsWith("image/"))"Load image" else "Download") }
            } else {
                bitmap?.let { Image(it.asImageBitmap(),contentDescription=attachment.name,modifier=Modifier.fillMaxWidth().heightIn(max=300.dp)) }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick={save.launch(attachment.name)}) { Text("Save") }
                    TextButton(onClick={openOrShare(false)}) { Text("Open") }
                    TextButton(onClick={openOrShare(true)}) { Text("Share") }
                }
            }
            if(error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
        }
    }
}
