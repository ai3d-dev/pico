package dev.ai3d.pico

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextArea
import com.pico.spatial.ui.design.TextField
import org.json.JSONArray
import org.json.JSONObject

private data class ReviewedRequest(
    val path: String,
    val body: JSONObject?,
    val id: String? = null,
    val token: String? = null,
    val estimate: String = "",
    val expires: Long = 0,
)

@Composable
internal fun WorkflowScreen(
    studio: StudioState,
    baseWorkflow: Workflow,
    connection: Connection,
    back: () -> Unit,
    connect: () -> Unit,
    onJob: (String) -> Unit,
) {
    val task = rememberPanelTask()
    var workflow by remember(baseWorkflow) { mutableStateOf(baseWorkflow) }
    var draft by remember(baseWorkflow) { mutableStateOf(RequestDraft(WorkflowFields.values(baseWorkflow))) }
    val values = draft.values
    val jsonMode = draft.json != null
    var showParameters by remember(baseWorkflow, connection.serial) { mutableStateOf(false) }
    var advanced by remember(baseWorkflow) { mutableStateOf(false) }
    var review by remember(baseWorkflow, connection.serial) { mutableStateOf<ReviewedRequest?>(null) }
    var response by remember(baseWorkflow, connection.serial) { mutableStateOf<JSONObject?>(null) }
    var guide by remember(baseWorkflow) { mutableStateOf<String?>(null) }
    var showGuide by remember(baseWorkflow) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(review, response, task.message) {
        if (review != null || response != null || task.message != null) scroll.scrollTo(0)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Action("Back", enabled = !task.busy, onClick = back)
        SectionTitle(workflow.title, workflow.description.take(360).ifBlank { null })
        task.message?.let { InlineMessage(it, true) }
        if (task.busy) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator()
                Text("Contacting AI3D…", color = Muted)
            }
        }

        val reviewed = review
        if (reviewed != null) {
            SurfaceCard {
                Text(
                    if (workflow.isJob) "Confirm generation" else "Confirm operation",
                    style = PicoTheme.typography.titleLarge,
                    color = Color.White,
                )
                if (workflow.isJob) {
                    InlineMessage(reviewed.estimate.ifBlank { "AI3D did not provide a credit estimate for this operation." })
                    Text("AI3D may reserve credits when you submit. Final usage can change the charge.", color = Muted)
                }
                val confirmation = workflow.confirmation(reviewed.body)
                Text("${workflow.method} ${reviewed.path.substringBefore('?')}", color = Muted)
                if (confirmation.message.isNotEmpty()) InlineMessage(confirmation.message, confirmation.publishes)
                if (reviewed.body != null || '?' in reviewed.path) {
                    Action(if (showParameters) "Hide parameters" else "Show parameters", enabled = !task.busy) {
                        showParameters = !showParameters
                    }
                    if (showParameters) {
                        Text(parameterSummary(reviewed.path, reviewed.body).ifBlank { "No parameters" }, color = Muted)
                        Text("Choose Edit request to inspect all values.", color = Muted)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Action(
                        confirmation.action,
                        enabled = !task.busy,
                        primary = true,
                    ) {
                        task.run {
                            check(connection.serial == studio.connection.value.serial) { "Account changed. Review the request again." }
                            if (workflow.isJob) {
                                check(reviewed.expires == 0L || System.currentTimeMillis() / 1000 < reviewed.expires) {
                                    "This estimate expired. Edit the request to refresh it."
                                }
                                val submitted = studio.submit(
                                    reviewed.path,
                                    checkNotNull(reviewed.body),
                                    checkNotNull(reviewed.id),
                                    reviewed.token,
                                ).jobPayload()
                                val jobId = submitted.jobId()
                                check(jobId.isNotBlank()) {
                                    "AI3D didn’t return a job ID. Open Jobs to recover this submission."
                                }
                                onJob(jobId)
                            } else {
                                response = studio.runTool(workflow.method, reviewed.path, reviewed.body)
                                review = null
                            }
                        }
                    }
                    Action("Edit request", enabled = !task.busy) {
                        review = null
                        task.message = null
                    }
                }
            }
            return@Column
        }
        response?.let { result ->
            SurfaceCard {
                Text("Result", style = PicoTheme.typography.titleMedium, color = Color.White)
                Text(result.toString(2).take(40_000), color = Muted)
                Action("Close result") { response = null }
            }
        }

        if (workflow.requiresKey && !connection.connected) {
            SurfaceCard {
                Text("Connect your AI3D API key to run this request.", color = Muted)
                Action("Connect AI3D", primary = true, onClick = connect)
            }
        }
        if (workflow.sourceModels.isNotEmpty()) {
            Text("Supported source jobs use ${workflow.sourceModels.joinToString()}.", color = Muted)
        }
        val modelId = workflow.guideUrl?.let { workflow.id }
        if (modelId != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(if (showGuide) "Hide model guide" else "Read model guide", enabled = !task.busy) {
                    if (showGuide) showGuide = false
                    else task.run {
                        guide = guide ?: studio.api.modelGuide(modelId)
                        showGuide = true
                    }
                }
                if (modelId == "hy-motion-mixamo") {
                    Action("Open license") {
                        studio.context.openWeb("https://api.ai3d.dev/v2/models/hy-motion-mixamo/license.txt")
                    }
                }
            }
            if (showGuide) guide?.let { SurfaceCard { Text(it.take(40_000), color = Muted) } }
        }

        val canSendBody = workflow.method == "POST" || workflow.method == "PATCH"
        val basicFields = workflow.fields.filter { field ->
            field.required || field.location != FieldLocation.INPUT ||
                field.defaultValue.isEmpty() && (
                    field.type == FieldType.MULTILINE || field.type == FieldType.URL ||
                        field.name in setOf("image_urls", "reference_image_urls", "reference_video_urls")
                    ) ||
                field.id in workflow.requireOneOf || field.name == "accepted" || field.name == "prompt_mode"
        }
        val shown = if (advanced) workflow.fields else basicFields
        val fields = if (jsonMode) shown.filter {
            it.location == FieldLocation.PATH || it.location == FieldLocation.QUERY
        } else shown

        if (fields.isNotEmpty()) SurfaceCard {
            fields.forEach { field ->
                val mediaType = when {
                    field.location == FieldLocation.VIEW || field.name in setOf(
                        "image_url", "reference_image_url", "image_urls", "reference_image_urls",
                    ) -> "image/*"
                    field.name in setOf("video_url", "reference_video_urls") -> "video/*"
                    else -> null
                }
                WorkflowInput(
                    field,
                    values[field.id].orEmpty(),
                    !task.busy && !jsonMode,
                    onChange = { draft = draft.update(field, it) },
                    upload = mediaType?.takeIf { connection.connected }?.let { type ->
                        {
                            task.run {
                                val old = values[field.id].orEmpty().trim()
                                val existingArray = if (field.type == FieldType.ARRAY && old.startsWith("[")) JSONArray(old) else null
                                val selection = Documents.open(studio.context, type) ?: return@run
                                val uploaded = selection.use {
                                    check(connection.serial == studio.connection.value.serial) { "Account changed. Select the file again." }
                                    studio.upload(it.uri)
                                }
                                val value = when {
                                    field.type != FieldType.ARRAY -> uploaded
                                    existingArray != null -> existingArray.put(uploaded).toString(2)
                                    else -> listOf(old, uploaded).filter { it.isNotBlank() }.joinToString("\n")
                                }
                                draft = draft.update(field, value)
                            }
                        }
                    },
                )
            }
        }

        if (canSendBody) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!jsonMode && workflow.fields.size > basicFields.size) {
                    Action(if (advanced) "Hide model options" else "Model options", enabled = !task.busy) {
                        advanced = !advanced
                        if (advanced && modelId != null) task.run {
                            val modelGuide = guide ?: studio.api.modelGuide(modelId)
                            guide = modelGuide
                            workflow = WorkflowCatalog.withGuide(baseWorkflow, modelGuide)
                        }
                    }
                }
                val switchLabel = when {
                    draft.edited -> "Discard JSON edits and use form"
                    jsonMode -> "Use form fields"
                    else -> "Edit request JSON"
                }
                Action(switchLabel, enabled = !task.busy) {
                    task.run {
                        draft = if (jsonMode) draft.useForm(discardEdits = draft.edited) else draft.openJson(workflow)
                    }
                }
            }
        }

        if (jsonMode) SurfaceCard {
            Text("Request body", color = Color.White)
            Text("This JSON replaces the form body. Return to the form to change the target.", color = Muted)
            TextArea(
                value = draft.json.orEmpty(),
                onValueChange = { draft = draft.copy(json = it) },
                enabled = !task.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp),
                textStyle = PicoTheme.typography.bodyLarge.copy(color = Color.White),
            )
        }

        Action(
            when {
                workflow.isJob && workflow.quotePath != null -> "Review estimate"
                workflow.isJob -> "Review generation"
                workflow.method == "GET" -> "Run query"
                else -> "Review operation"
            },
            enabled = !task.busy && (!workflow.requiresKey || connection.connected),
            primary = true,
        ) {
            task.run {
                check(connection.serial == studio.connection.value.serial) { "Account changed. Review the request again." }
                val (path, body) = draft.prepare(workflow)
                showParameters = false
                if (workflow.isJob) {
                    val payload = checkNotNull(body)
                    val id = studio.submissionId(path, payload)
                    val quote = if (workflow.quotePath != null) studio.quote(path, payload, id) else null
                    val estimate = if (quote != null) priceLabel(quote) else {
                        optionalPrice(workflow.priceModel(payload), studio.api::prices)?.let(::defaultEstimateLabel).orEmpty()
                    }
                    review = ReviewedRequest(
                        path, payload, id,
                        quote?.value("quote_token")?.takeIf { it.isNotEmpty() },
                        estimate,
                        quote?.optLong("expires_at") ?: 0,
                    )
                } else if (workflow.method == "GET") {
                    response = studio.runTool(workflow.method, path, null)
                } else {
                    review = ReviewedRequest(path, body)
                }
            }
        }
    }
}

@Composable
private fun WorkflowInput(
    field: WorkflowField,
    value: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
    upload: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(field.label + if (field.required) " · Required" else "", color = Color.White)
        if (field.hint.isNotBlank()) Text(field.hint, color = Muted, style = PicoTheme.typography.bodySmall)
        when {
            field.type == FieldType.BOOLEAN -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!field.required && field.defaultValue.isEmpty()) {
                        Action("Default", enabled, value.isEmpty()) { onChange("") }
                    }
                    val license = field.name == "accepted"
                    Action(if (license) "Decline" else "Off", enabled, value.equals("false", true)) { onChange("false") }
                    Action(if (license) "Accept license" else "On", enabled, value.equals("true", true)) { onChange("true") }
                }
            }
            field.options.isNotEmpty() && field.options.size <= 8 && field.options.all { it.length <= 22 } -> {
                field.options.chunked(4).forEach { group ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        group.forEach { option ->
                            Action(option, enabled, value == option) { onChange(if (!field.required && value == option) "" else option) }
                        }
                    }
                }
            }
            field.type in listOf(FieldType.MULTILINE, FieldType.ARRAY, FieldType.OBJECT) ->
                TextArea(
                    value = value,
                    onValueChange = onChange,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 240.dp),
                    textStyle = PicoTheme.typography.bodyLarge.copy(color = Color.White),
                )
            else -> TextField(
                value = value,
                onValueChange = onChange,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                textStyle = PicoTheme.typography.bodyLarge.copy(color = Color.White),
                placeholder = {
                    Text(
                        when {
                            field.options.isNotEmpty() -> field.options.joinToString(", ")
                            field.type == FieldType.URL -> "https://"
                            else -> field.label
                        },
                        color = Muted,
                    )
                },
            )
        }
        if (upload != null) Action("Upload from headset", enabled, onClick = upload)
    }
}
