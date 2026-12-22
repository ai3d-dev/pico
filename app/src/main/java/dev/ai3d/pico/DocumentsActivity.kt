package dev.ai3d.pico

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

internal object Documents {
    private val requests = mutableMapOf<String, CancellableContinuation<Uri?>>()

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

    fun complete(token: String, uri: Uri?) {
        synchronized(requests) { requests.remove(token) }?.resume(uri)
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
            Documents.complete(token, data?.data?.takeIf { resultCode == RESULT_OK && it.scheme == "content" })
            finish()
        }
    }
}
