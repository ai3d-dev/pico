package dev.ai3d.pico

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ArtifactCache(
    private val cacheDir: File,
    private val fileLimit: Long = MAX_SPATIAL_PREVIEW_BYTES,
    private val freeBytes: (File) -> Long = { Long.MAX_VALUE },
) {
    private val previews = File(cacheDir, "previews")
    private val transfers = Mutex()
    private val capacity = 2 * fileLimit

    // Run once before any new transfers. Never delete an active OkHttp staging file.
    fun sweep() {
        for (dir in listOf(cacheDir, previews, File(cacheDir, "spatial-samples"))) {
            for (file in dir.listFiles().orEmpty()) {
                val name = file.name
                if (name.startsWith(".ai3d-") && name.endsWith(".part") ||
                    dir == cacheDir && name.startsWith("export-") && name.endsWith(".tmp") ||
                    dir.name == "spatial-samples" && name.startsWith("field-camera-") && name.endsWith(".tmp")
                ) file.delete()
            }
        }
        if (previews.isDirectory) prune(null, capacity)
    }

    private fun prune(keep: File?, limit: Long): Long {
        val files = previews.listFiles() ?: error("Couldn’t read the preview cache.")
        var size = files.sumOf { it.length() }
        val cutoff = System.currentTimeMillis() - 86_400_000
        for (file in files.sortedBy { it.lastModified() }) {
            if (file == keep) continue
            if (file.lastModified() >= cutoff && size <= limit) break
            val bytes = file.length()
            if (file.delete()) size -= bytes
        }
        return size
    }

    suspend fun <T> preview(
        name: String,
        download: suspend (File, Long) -> Unit,
        read: suspend (File) -> T,
    ): T = transfers.withLock {
        val target = File(previews, name)
        val limit = withContext(Dispatchers.IO) {
            check(previews.mkdirs() || previews.isDirectory) { "Couldn’t open the preview cache." }
            if (target.isFile && target.length() in 1..fileLimit) {
                target.setLastModified(System.currentTimeMillis())
                prune(target, capacity)
                return@withContext null
            }
            val used = prune(null, capacity - fileLimit)
            val available = minOf(fileLimit, capacity - used, freeBytes(previews))
            check(available > 0) { "Free up storage to preview this file." }
            available
        }
        if (limit != null) {
            currentCoroutineContext().ensureActive()
            // OkHttp finishes the staging write in its own callback. Hold the
            // reservation until it has actually closed the file, even on tab change.
            withContext(NonCancellable) { download(target, limit) }
            currentCoroutineContext().ensureActive()
        }
        read(target)
    }

    suspend fun <T> export(block: suspend (File) -> T): T = transfers.withLock {
        withContext(Dispatchers.IO) {
            val temp = File.createTempFile("export-", ".tmp", cacheDir)
            try {
                block(temp)
            } finally {
                temp.delete()
            }
        }
    }
}
