package dev.ai3d.pico

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val activeStatuses = setOf("queued", "submitting", "running", "finalizing", "pending", "processing")

@Composable
internal fun JobsScreen(studio: StudioState, selectedId: String?, onSelected: (String?) -> Unit) {
    val connection by studio.connection.collectAsState()
    if (!connection.connected) {
        SectionTitle("Jobs", "Connect your API key in Account to browse private results and open jobs by ID.")
        return
    }

    key(connection.serial, selectedId) {
        if (selectedId.isNullOrEmpty()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                JobHistory(studio) { onSelected(it) }
            }
        } else {
            JobDetails(studio, selectedId) { onSelected(null) }
        }
    }
}

@Composable
private fun JobHistory(studio: StudioState, open: (String) -> Unit) {
    var pages by remember { mutableStateOf(listOf<String?>(null)) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var jobs by remember { mutableStateOf(emptyList<JSONObject>()) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pages, refresh) {
        loading = true
        message = null
        try {
            val currentCursor = pages.last()
            val result = studio.creations(currentCursor)
            jobs = (result.optJSONArray("creations")?.objects() ?: emptyList())
                .filter { jobIdFormat.matches(it.jobId()) }
                .distinctBy { it.jobId() }
            nextCursor = result.value("next_cursor").takeIf { it.isNotBlank() && it !in pages }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = e.displayMessage()
        } finally {
            loading = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("Jobs")
        RecoverSubmission(studio, open)
        OpenById(open)

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle("Creation history")
            Action("Refresh", enabled = !loading) { refresh++ }
        }

        if (loading) InlineMessage("Loading jobs…")
        message?.let { InlineMessage(it, error = true) }
        if (!loading && message == null && jobs.isEmpty()) InlineMessage("No jobs on this page.")

        for (job in jobs) key(job.jobId()) {
            val id = job.jobId()
            SurfaceCard {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(job.value("model").ifBlank { "AI3D creation" }, maxLines = 1)
                        Text(listOfNotNull(statusLabel(job.value("status")), shortDate(job.value("created_at")))
                            .joinToString("  ·  "), maxLines = 2)
                    }
                    Action("Open job", enabled = !loading) { open(id) }
                }
            }
        }

        if (pages.size > 1 || nextCursor != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (pages.size > 1) Action("Newer jobs", enabled = !loading) {
                    jobs = emptyList()
                    pages = pages.dropLast(1)
                }
                val older = nextCursor
                if (older != null) Action("Older jobs", enabled = !loading) {
                    jobs = emptyList()
                    pages = pages + older
                }
            }
        }
    }
}

@Composable
private fun OpenById(open: (String) -> Unit) {
    var entered by remember { mutableStateOf("") }
    SurfaceCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = entered,
                onValueChange = { entered = it.take(128) },
                modifier = Modifier.weight(1f),
                textStyle = PicoTheme.typography.bodyLarge.copy(color = androidx.compose.ui.graphics.Color.White),
                placeholder = { Text("Paste AI3D job ID", color = Muted) },
                singleLine = true,
            )
            Action("Find job", enabled = jobIdFormat.matches(entered.trim())) { open(entered.trim()) }
        }
    }
}

@Composable
private fun RecoverSubmission(studio: StudioState, open: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(studio.pending()) }
    var busy by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    if (pending == null) return

    SurfaceCard {
        SectionTitle("Pending submission", "Check whether AI3D accepted your previous request.")
        if (confirmForget) {
            InlineMessage("AI3D may still finish and charge for the original request. You can check your creation history later.")
        }
        message?.let { InlineMessage(it, error = true) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (confirmForget) {
                Action("Keep tracking", enabled = !busy) { confirmForget = false }
                Action("Forget request", enabled = !busy) {
                    scope.launch {
                        busy = true
                        try {
                            studio.forgetPending()
                            pending = studio.pending()
                            check(pending == null) { "Could not clear the pending submission on this device." }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            message = e.displayMessage()
                        } finally {
                            busy = false
                        }
                    }
                }
            } else {
                Action(if (busy) "Checking…" else "Check request", enabled = !busy, primary = true) {
                    scope.launch {
                        busy = true
                        message = null
                        try {
                            val result = studio.recover()
                            if (result == null) {
                                message = "AI3D has not found the original job yet. Check again before starting a new run."
                            } else {
                                pending = null
                                open(result.jobId())
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            message = e.displayMessage()
                        } finally {
                            busy = false
                        }
                    }
                }
                Action("Forget…", enabled = !busy) { confirmForget = true }
            }
        }
    }
}

@Composable
private fun JobDetails(studio: StudioState, id: String, back: () -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = remember(studio) { studio.context.getSystemService(ClipboardManager::class.java) }

    LaunchedEffect(id, refresh) {
        var failures = 0
        while (true) {
            var secondsUntilNext = 4L
            try {
                val current = studio.job(id).jobPayload()
                check(current.jobId().equals(id, ignoreCase = true)) { "AI3D returned a different job ID." }
                job = current
                error = null
                failures = 0
                if (current.value("status").lowercase(Locale.ROOT) !in activeStatuses) break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.displayMessage()
                val status = (e as? ApiException)?.status
                if (status !in setOf(0, 408, 429) && (status == null || status < 500)) break
                failures++
                if (failures >= 5) break
                secondsUntilNext = maxOf(4L shl failures, (e as? ApiException)?.retryAfterSeconds ?: 0L)
                    .coerceAtMost(90L)
            } finally {
                loading = false
            }
            delay(secondsUntilNext * 1000L)
        }
    }

    val artifacts = job?.optJSONArray("artifacts")?.objects().orEmpty()
        .filter { it.value("name").isNotBlank() }.distinctBy { it.value("name") }
    val scope = rememberCoroutineScope()
    val transfers = remember { mutableMapOf<String, ArtifactTransfer>() }
    var expanded by remember { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Action("Back to jobs", onClick = back)
                    Action("Refresh") { refresh++ }
                }
                val current = job
                if (current == null) {
                    SectionTitle("Job details")
                    if (loading) InlineMessage("Looking up job…")
                    error?.let { InlineMessage(it, error = true) }
                    return@Column
                }
                val status = current.value("status").lowercase(Locale.ROOT)
                SectionTitle(current.value("model").ifBlank { "AI3D job" }, statusLabel(status))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(id, Modifier.weight(1f))
                    if (clipboard != null) Action(if (copied) "Copied" else "Copy job ID") {
                        clipboard.setPrimaryClip(ClipData.newPlainText("AI3D job ID", id))
                        copied = true
                    }
                }
                error?.let { InlineMessage(it, error = true) }
                when {
                    status == "submission_unknown" ->
                        InlineMessage("AI3D could not confirm provider submission. Use Refresh to check this job before starting another run.")
                    status == "failed" ->
                        InlineMessage("The job did not finish. You can still open any files AI3D had already saved.", error = true)
                    status in activeStatuses ->
                        InlineMessage("AI3D is working on this job. You can leave this panel and return later.")
                }
                val charge = current.optJSONObject("billing")?.optLong("charged_nano_usd", -1L)
                if (charge != null && charge >= 0) {
                    val dollars = java.math.BigDecimal.valueOf(charge, 9).stripTrailingZeros().toPlainString()
                    Text("Charged USD $dollars")
                }
                SectionTitle("Outputs")
                if (artifacts.isEmpty()) {
                    InlineMessage(if (status in activeStatuses) "No files are available yet." else "No files are available for this job.")
                }
                if ((current.optJSONArray("artifact_warnings")?.length() ?: 0) > 0) {
                    InlineMessage("AI3D reported that some outputs could not be saved.")
                }
            }
        }
        items(artifacts, key = { it.value("name") }) { artifact ->
            val name = artifact.value("name")
            ArtifactCard(
                studio, id, name, artifact, transfers.getOrPut(name) { ArtifactTransfer(scope) },
                expanded == name, toggle = { expanded = if (expanded == name) null else name },
            )
        }
    }
}

// Explicit saves and spatial opens belong to the job, so scrolling an output
// off screen only disposes its bitmap and cancels its inline image load.
private class ArtifactTransfer(private val scope: CoroutineScope) {
    var activity by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)
        private set

    fun run(label: String, task: suspend () -> Unit) {
        if (activity != null) return
        activity = label
        message = null
        failed = false
        scope.launch {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                message = e.displayMessage()
            } finally {
                activity = null
            }
        }
    }
}

@Composable
private fun ArtifactCard(
    studio: StudioState,
    jobId: String,
    name: String,
    artifact: JSONObject,
    transfer: ArtifactTransfer,
    expanded: Boolean,
    toggle: () -> Unit,
) {
    val navigator = LocalSpatialNavigator.current
    val url = artifact.value("download_url").ifEmpty { "/v2/jobs/$jobId/artifacts/${Uri.encode(name)}" }
    val mime = artifact.value("content_type").substringBefore(';').trim().ifBlank { "application/octet-stream" }
    val nativePreview = supportsSpatialPreview(name)
    val imagePreview = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("jpg", "jpeg", "png", "webp")
    val size = artifact.optLong("size", -1L)
    val sizeLabel = when {
        size >= 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MiB", size / (1024.0 * 1024))
        size >= 1024 -> String.format(Locale.getDefault(), "%.1f KiB", size / 1024.0)
        size >= 0 -> "$size bytes"
        else -> null
    }

    SurfaceCard {
        Text(name, maxLines = 2)
        val attributes = listOfNotNull(
            artifact.value("role").takeIf { it.isNotEmpty() },
            artifact.value("variant").takeIf { it.isNotEmpty() },
            sizeLabel,
        )
        if (attributes.isNotEmpty()) Text(attributes.joinToString("  ·  "))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if ((nativePreview || imagePreview) && size <= MAX_SPATIAL_PREVIEW_BYTES) {
                Action(
                    label = when {
                        nativePreview -> "Open spatial preview"
                        expanded -> "Hide preview"
                        else -> "Show image"
                    },
                    enabled = transfer.activity == null,
                    primary = true,
                ) {
                    if (nativePreview) {
                        transfer.run("Loading preview…") {
                            val target = studio.preview(url, name) { file, owner -> PreviewTarget(file, name, owner) }
                            navigator.openSpatialPreview(studio, target)
                            transfer.message = "Look right for the 3D preview →"
                        }
                    } else toggle()
                }
            }
            Action("Save file", enabled = transfer.activity == null) {
                transfer.run("Saving file…") {
                    val destination = Documents.save(studio.context, mime, name.substringAfterLast('/'))
                    if (destination != null) {
                        destination.use { studio.export(url, it.uri) }
                        transfer.message = "Saved $name."
                    }
                }
            }
        }
        transfer.activity?.let { InlineMessage(it) }
        transfer.message?.let { InlineMessage(it, error = transfer.failed) }
        if (imagePreview && expanded) {
            var image by remember(url) { mutableStateOf<ImageBitmap?>(null) }
            var error by remember(url) { mutableStateOf<String?>(null) }
            LaunchedEffect(url) {
                try {
                    image = studio.preview(url, name) { file, _ -> decodeImage(file) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.displayMessage()
                }
            }
            image?.let {
                Image(
                    bitmap = it,
                    contentDescription = name,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                    contentScale = ContentScale.Fit,
                )
            } ?: InlineMessage(error ?: "Loading preview…", error = error != null)
        }
    }
}

private suspend fun decodeImage(file: File): ImageBitmap = withContext(Dispatchers.IO) {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    check(options.outWidth > 0 && options.outHeight > 0) { "Could not read the image preview." }
    var sample = 1
    while (maxOf(options.outWidth, options.outHeight).toLong() > sample * 1536L) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
        ?: error("Could not read the image preview.")
}

private fun shortDate(text: String): String? = runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault()).format(Instant.parse(text))
}.getOrNull()

private fun statusLabel(status: String): String = when (status.lowercase(Locale.ROOT)) {
    "queued", "pending" -> "Queued"
    "submitting" -> "Submitting"
    "running", "processing" -> "Generating"
    "finalizing" -> "Saving outputs"
    "succeeded" -> "Complete"
    "failed" -> "Failed"
    "submission_unknown" -> "Submission status unknown"
    else -> "Status unavailable"
}
