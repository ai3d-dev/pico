package dev.ai3d.pico

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.io.Closeable
import java.util.UUID
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

internal object Documents {
    private val requests = mutableMapOf<String, CancellableContinuation<DocumentAccess?>>()

    suspend fun open(context: Context, mime: String) =
        pick(context, Intent.ACTION_OPEN_DOCUMENT, mime)

    suspend fun save(context: Context, mime: String, name: String) =
        pick(context, Intent.ACTION_CREATE_DOCUMENT, mime, name)

    private suspend fun pick(context: Context, action: String, mime: String, name: String? = null) =
        suspendCancellableCoroutine { result ->
            val token = UUID.randomUUID().toString()
            synchronized(requests) { requests[token] = result }
            result.invokeOnCancellation { synchronized(requests) { requests.remove(token) } }
            val intent = Intent(context, DocumentsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("token", token)
                .putExtra("action", action)
                .putExtra("mime", mime)
                .putExtra("name", name)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                complete(token, null)
            }
        }

    fun complete(token: String, access: DocumentAccess?) {
        val request = synchronized(requests) { requests.remove(token) }
        if (request == null) access?.close()
        else request.resume(access) { _, undelivered, _ -> undelivered?.close() }
    }

    fun denied(token: String) {
        synchronized(requests) { requests.remove(token) }?.resumeWithException(
            IllegalStateException("The document provider did not grant access to the selected file."),
        )
    }

    fun clearPreviousGrants(resolver: ContentResolver) {
        for (permission in resolver.persistedUriPermissions) {
            val read = if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
            val write = if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
            if (read or write != 0) {
                runCatching { resolver.releasePersistableUriPermission(permission.uri, read or write) }
            }
        }
    }
}

internal class DocumentAccess(
    val uri: Uri,
    private val resolver: ContentResolver,
    private val mode: Int,
) : Closeable {
    override fun close() {
        runCatching { resolver.releasePersistableUriPermission(uri, mode) }
    }
}

class DocumentsActivity : Activity() {
    private val token: String get() = intent.getStringExtra("token").orEmpty()

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val picker = Intent(intent.getStringExtra("action"))
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(intent.getStringExtra("mime") ?: "application/octet-stream")
            .addFlags(accessMode() or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        intent.getStringExtra("name")?.let { picker.putExtra(Intent.EXTRA_TITLE, it) }
        try {
            startActivityForResult(picker, 1)
        } catch (_: ActivityNotFoundException) {
            Documents.complete(token, null)
            finish()
        }
    }

    @Deprecated("Android delivers Storage Access Framework results through this bridge.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1) {
            val uri = data?.data?.takeIf { resultCode == RESULT_OK && it.scheme == "content" }
            try {
                if (uri == null) {
                    Documents.complete(token, null)
                } else {
                    // Transfer outlives this activity and its temporary URI grant.
                    val mode = accessMode()
                    contentResolver.takePersistableUriPermission(uri, mode)
                    Documents.complete(token, DocumentAccess(uri, contentResolver, mode))
                }
            } catch (_: SecurityException) {
                Documents.denied(token)
            } finally {
                finish()
            }
        }
    }

    private fun accessMode() = if (intent.getStringExtra("action") == Intent.ACTION_CREATE_DOCUMENT) {
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    } else {
        Intent.FLAG_GRANT_READ_URI_PERMISSION
    }
}
