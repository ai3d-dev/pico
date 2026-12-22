package dev.ai3d.pico

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class PendingJob(val id: String, val fingerprint: String)

internal class StudioState(val context: Context) {
    val api = Ai3dApi()
    private val scope = MainScope()
    private val session = StudioSession(KeyStore(context))
    val connection = session.connection
    // Count free space only. A disposable preview should not force other apps to evict their data.
    private val cache = ArtifactCache(context.cacheDir) { StatFs(it.path).availableBytes }
    private val cleanup = scope.async(Dispatchers.IO) { cache.sweep() }
    private val pendingStore = context.getSharedPreferences("pending_jobs", Context.MODE_PRIVATE)
    private val submitMutex = Mutex()
    init {
        scope.launch { session.restore() }
    }

    suspend fun connect(candidate: String, remember: Boolean, onCommit: () -> Unit) =
        session.connect(candidate, remember, { api.account(it) }, onCommit)

    fun disconnect(serial: Long) {
        scope.launch { session.disconnect(serial) }
    }

    fun selectPreview(target: PreviewTarget) = session.selectPreview(target)

    suspend fun sample(): File {
        cleanup.await()
        return loadPreviewSample(context)
    }

    private fun pendingSlot(key: ActiveKey) = "pending:" + digest(key.value)

    fun pending(): PendingJob? {
        if (!connection.value.connected) return null
        return pending(pendingSlot(session.active()))
    }

    private fun pending(slot: String): PendingJob? {
        val stored = pendingStore.getString(slot, null) ?: return null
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

    suspend fun account() = session.authenticated(checkAccount = true) { api.account(it.value) }
    suspend fun creations(cursor: String?) = session.authenticated { api.creations(it.value, cursor) }
    suspend fun job(id: String) = session.authenticated { api.job(it.value, id) }
    suspend fun quote(path: String, body: JSONObject, id: String) =
        session.authenticated { api.quote(it.value, body, path, id) }

    suspend fun submit(path: String, body: JSONObject, id: String, token: String?): JSONObject =
        session.authenticated { key ->
            submitMutex.withLock {
                session.ensureCurrent(key)
                val slot = pendingSlot(key)
                val fingerprint = digest(path + "\n" + body.toString())
                val previous = pending(slot)
                check(previous == null || previous.id == id && previous.fingerprint == fingerprint) {
                    "Recover the pending submission before submitting another request."
                }
                withContext(Dispatchers.IO) {
                    check(pendingStore.edit().putString(slot, "$id:$fingerprint").commit()) {
                        "Couldn’t record this submission on the headset."
                    }
                }
                session.ensureCurrent(key)
                try {
                    val response = api.submit(key.value, body, id, path, token)
                    response.requireJobId()
                    clearPending(slot)
                    response
                } catch (e: ApiException) {
                    if (previous == null && !e.possiblySubmitted && e.status != 409) clearPending(slot)
                    throw e
                }
            }
        }

    suspend fun recover(): JSONObject? = session.authenticated { key ->
        submitMutex.withLock {
            session.ensureCurrent(key)
            val slot = pendingSlot(key)
            val id = pending(slot)?.id ?: return@withLock null
            val job = try {
                api.recover(key.value, id).jobPayload()
            } catch (e: ApiException) {
                if (e.status != 404) throw e
                return@withLock null
            }
            job.requireJobId()
            clearPending(slot)
            job
        }
    }

    suspend fun forgetPending() = session.authenticated { key ->
        submitMutex.withLock {
            session.ensureCurrent(key)
            clearPending(pendingSlot(key))
        }
    }

    @SuppressLint("ApplySharedPref")
    private suspend fun clearPending(slot: String) = withContext(Dispatchers.IO) {
        check(pendingStore.edit().remove(slot).commit()) {
            "Couldn’t clear the submission record. Check Jobs before retrying."
        }
    }

    suspend fun runTool(method: String, path: String, body: JSONObject?) =
        if (connection.value.connected) session.authenticated { api.request(it.value, method, path, body) }
        else api.request(null, method, path, body)

    suspend fun upload(uri: Uri): String = session.authenticated { key ->
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val mime = resolver.getType(uri) ?: error("Couldn’t determine the selected file’s type.")
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "source"
            val stream = resolver.openInputStream(uri) ?: error("Couldn’t read the selected file.")
            stream.use {
                session.ensureCurrent(key)
                api.upload(key.value, it, mime, name)
            }
        }
    }

    suspend fun <T> preview(url: String, name: String, read: suspend (File, PreviewOwner) -> T): T =
        session.authenticated { key ->
            val extension = name.substringAfterLast('.', "").lowercase()
            require(supportsSpatialPreview(name) || extension in setOf("jpg", "jpeg", "png", "webp")) {
                "This file format can be saved from the job."
            }
            cleanup.await()
            val filename = digest(key.value + "\n" + url) + "." + extension
            cache.preview(filename, download = { target, limit ->
                session.ensureCurrent(key)
                api.download(key.value, url, target, limit)
            }) {
                session.ensureCurrent(key)
                read(it, key.previewOwner)
            }
        }

    suspend fun export(url: String, destination: Uri) = session.authenticated { key ->
        cleanup.await()
        cache.export { file ->
            session.ensureCurrent(key)
            api.download(key.value, url, file)
            session.ensureCurrent(key)
            val output = context.contentResolver.openOutputStream(destination, "wt")
                ?: error("Couldn’t write to the chosen location.")
            output.use { stream -> file.inputStream().use { it.copyTo(stream) } }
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

internal val jobIdFormat = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

internal fun JSONObject.requireJobId(): String = jobPayload().jobId().also {
    check(jobIdFormat.matches(it)) { "AI3D didn’t confirm a usable job ID. Check the pending request in Jobs." }
}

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
