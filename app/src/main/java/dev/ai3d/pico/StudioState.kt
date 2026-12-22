package dev.ai3d.pico

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class Connection(val serial: Long, val connected: Boolean, val remembered: Boolean)
internal data class PendingJob(val id: String, val fingerprint: String)

internal class StudioState(val context: Context) {
    val api = Ai3dApi()
    private val keyStore = KeyStore(context)
    private val pendingStore = context.getSharedPreferences("pending_jobs", Context.MODE_PRIVATE)
    private val submitMutex = Mutex()
    @Volatile private var key: String? = runCatching { keyStore.load() }.getOrNull()
    private val connectionState = MutableStateFlow(Connection(0, key != null, key != null))
    val connection = connectionState.asStateFlow()

    suspend fun connect(candidate: String, remember: Boolean) {
        api.account(candidate)
        withContext(Dispatchers.IO) {
            if (remember) keyStore.save(candidate) else keyStore.clear()
        }
        key = candidate
        connectionState.value = Connection(connectionState.value.serial + 1, true, remember)
    }

    suspend fun disconnect() {
        withContext(Dispatchers.IO) { keyStore.clear() }
        key = null
        connectionState.value = Connection(connectionState.value.serial + 1, false, false)
    }

    private fun activeKey() = key ?: error("Connect your AI3D API key to continue.")
    private fun pendingSlot() = "pending:" + digest(activeKey())
    fun pending(): PendingJob? {
        if (!connectionState.value.connected) return null
        val stored = pendingStore.getString(pendingSlot(), null) ?: return null
        val values = stored.split(':', limit = 2)
        return if (values.size == 2) PendingJob(values[0], values[1]) else null
    }

    fun submissionId(path: String, body: JSONObject): String {
        val previous = pending() ?: return UUID.randomUUID().toString()
        check(previous.fingerprint == digest(path + "\n" + body.toString())) {
            "Recover the previous submission in Jobs before starting a different request."
        }
        return previous.id
    }

    suspend fun account() = api.account(activeKey())
    suspend fun creations(cursor: String?) = api.creations(activeKey(), cursor)
    suspend fun job(id: String) = api.job(activeKey(), id)
    suspend fun quote(path: String, body: JSONObject, id: String) = api.quote(activeKey(), body, path, id)

    suspend fun submit(path: String, body: JSONObject, id: String, token: String?): JSONObject =
        submitMutex.withLock {
            val slot = pendingSlot()
            val fingerprint = digest(path + "\n" + body.toString())
            val previous = pending()
            check(previous == null || previous.id == id && previous.fingerprint == fingerprint) {
                "Recover the pending submission before submitting another request."
            }

            withContext(Dispatchers.IO) {
                check(pendingStore.edit().putString(slot, "$id:$fingerprint").commit()) {
                    "Couldn’t record this submission on the headset."
                }
            }
            try {
                val response = api.submit(activeKey(), body, id, path, token)
                if (response.jobPayload().jobId().isNotEmpty()) clearPending(slot)
                response
            } catch (e: ApiException) {
                if (previous == null && !e.possiblySubmitted && e.status != 409) clearPending(slot)
                throw e
            }
        }

    suspend fun recover(): JSONObject? = submitMutex.withLock {
        val id = pending()?.id ?: return@withLock null
        val slot = pendingSlot()
        val job = try {
            api.recover(activeKey(), id).jobPayload()
        } catch (e: ApiException) {
            if (e.status != 404) throw e
            return@withLock null
        }
        if (job.jobId().isBlank()) return@withLock null
        clearPending(slot)
        job
    }

    suspend fun forgetPending() = submitMutex.withLock {
        clearPending(pendingSlot())
    }

    // Complete the journal write before another request obtains the submission lock.
    @SuppressLint("ApplySharedPref")
    private suspend fun clearPending(slot: String) = withContext(Dispatchers.IO) {
        pendingStore.edit().remove(slot).commit()
        Unit
    }

    suspend fun runTool(method: String, path: String, body: JSONObject?) =
        api.request(key, method, path, body)

    suspend fun upload(uri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: error("Couldn’t determine the selected file’s type.")
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "source"
        val stream = resolver.openInputStream(uri) ?: error("Couldn’t read the selected file.")
        stream.use { api.upload(activeKey(), it, mime, name) }
    }

    suspend fun previewFile(url: String, name: String): File {
        val extension = name.substringAfterLast('.', "").lowercase()
        require(supportsSpatialPreview(name) || extension in setOf("jpg", "jpeg", "png", "webp")) {
            "This file format can be saved from the job."
        }
        val root = File(context.cacheDir, "previews")
        val target = withContext(Dispatchers.IO) {
            check(root.mkdirs() || root.isDirectory) { "Couldn’t open the preview cache." }
            val destination = File(root, digest(activeKey() + "\n" + url) + "." + extension)
            val now = System.currentTimeMillis()
            if (destination.isFile) destination.setLastModified(now)
            val entries = root.listFiles().orEmpty().filter { it != destination && !it.name.startsWith('.') }
                .sortedBy(File::lastModified)
            var size = entries.sumOf(File::length)
            for (entry in entries) {
                if (now - entry.lastModified() <= 86_400_000 && size <= 2 * MAX_SPATIAL_PREVIEW_BYTES) break
                val bytes = entry.length()
                if (entry.delete()) size -= bytes
            }
            destination
        }
        return if (target.isFile) target else api.download(activeKey(), url, target, MAX_SPATIAL_PREVIEW_BYTES)
    }

    suspend fun export(url: String, destination: Uri) = withContext(Dispatchers.IO) {
        val file = File.createTempFile("export-", ".tmp", context.cacheDir)
        try {
            api.download(activeKey(), url, file)
            val output = context.contentResolver.openOutputStream(destination, "wt")
                ?: error("Couldn’t write to the chosen location.")
            output.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        } finally {
            file.delete()
        }
    }

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}

internal fun JSONArray.objects(): List<JSONObject> =
    (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONObject.value(name: String): String =
    if (isNull(name)) "" else optString(name).trim()

internal fun JSONObject.jobPayload(): JSONObject = optJSONObject("job") ?: this

internal fun JSONObject.jobId() = value("job_id").ifEmpty { value("id") }

internal fun Throwable.displayMessage(): String = when (this) {
    is ApiException -> if (possiblySubmitted) {
        "AI3D didn’t confirm submission. Check the pending request in Jobs."
    } else when (status) {
        0 -> "Connection interrupted. Check your network and try again."
        401 -> "AI3D rejected this key. Connect again in Account."
        402 -> "There are insufficient credits for this request."
        403 -> "Your API key doesn’t allow this operation."
        404 -> "AI3D couldn’t find this item."
        409 -> message ?: "AI3D reports a conflict for this request."
        429 -> "AI3D is rate limiting requests. Wait a moment and try again."
        else -> message ?: "AI3D returned an error."
    }
    is IllegalArgumentException, is IllegalStateException -> message ?: "Check the request."
    else -> "Couldn’t complete this action. Try again."
}
