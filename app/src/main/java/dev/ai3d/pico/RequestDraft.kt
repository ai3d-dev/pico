package dev.ai3d.pico

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** A JSON edit belongs to exactly one form snapshot, including the target path. */
internal data class RequestDraft(
    val values: Map<String, String>,
    val json: String? = null,
    private val initialJson: String? = null,
    private val target: String? = null,
) {
    val edited get() = json != initialJson

    fun update(field: WorkflowField, value: String): RequestDraft {
        check(json == null) { "Return to the form before changing this request." }
        return copy(values = values + (field.id to value))
    }

    fun openJson(workflow: Workflow): RequestDraft {
        check(json == null)
        val path = WorkflowFields.path(workflow, values)
        val seed = WorkflowFields.jsonSeed(workflow, values)
        return RequestDraft(values, seed, seed, path)
    }

    fun useForm(discardEdits: Boolean = false): RequestDraft {
        check(!edited || discardEdits) { "Confirm discarding the JSON edits first." }
        return RequestDraft(values)
    }

    fun prepare(workflow: Workflow): Pair<String, JSONObject?> {
        val path = WorkflowFields.path(workflow, values)
        check(json == null || target == path) { "The target changed. Return to the form and review the request." }
        require(json == null || json.isNotBlank()) { "Enter a JSON request body or use the form fields." }
        val body = if (workflow.method == "POST" || workflow.method == "PATCH") {
            WorkflowFields.build(workflow, values, if (edited) json.orEmpty() else "")
        } else null
        return path to body
    }
}

internal data class Confirmation(val action: String, val message: String = "", val publishes: Boolean = false)

internal fun Workflow.confirmation(body: JSONObject?): Confirmation {
    val publish = body?.opt("publish") == true
    return when {
        path == "/v2/jobs/{job_id}/share" && method == "POST" -> when (body?.opt("public")) {
            true -> Confirmation("Make job public", "Anyone may see this job, its result and its original input image.", true)
            false -> Confirmation("Make job private", "This job will no longer be publicly shared.")
            else -> error("Choose whether to share this job.")
        }
        path == "/v2/scenes" && method == "POST" -> if (publish) {
            Confirmation("Publish scene", "Anyone may view this scene and its public manifest.", true)
        } else Confirmation("Create private scene", "This request creates a private scene.")
        isJob && publish -> Confirmation("Submit and publish", "This publishes the result and may expose the original input image.", true)
        isJob -> Confirmation("Submit job", "For private results, use a key configured to keep new jobs private.")
        else -> Confirmation("Run operation")
    }
}

internal fun Workflow.priceModel(body: JSONObject): String? {
    val selected = body.opt("model") as? String
    if (!selected.isNullOrBlank()) return selected
    if (path == "/v2/face-studio/jobs") {
        return fields.firstOrNull { it.id == "model" }?.defaultValue?.ifBlank { null } ?: "rodin-v2"
    }
    return modelId ?: id.takeUnless { ' ' in it }
}

internal suspend fun optionalPrice(model: String?, prices: suspend () -> JSONArray): JSONObject? {
    if (model == null) return null
    return try {
        prices().objects().firstOrNull { it.value("model") == model }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

// Keep unknown free-form values, secrets and signed URLs out of the confirmation summary.
internal fun parameterSummary(path: String, body: JSONObject?): String {
    val query = path.substringAfter('?', "").split('&').filter { it.isNotBlank() }.map { it.substringBefore('=') }
    val fields = body?.keys()?.asSequence()?.take(40)?.map { name ->
        val value = body.opt(name)
        val display = when {
            value is Boolean -> value.toString()
            value is String && name in setOf("model", "source_job_id", "world_job_id") -> value.take(96)
            value is JSONArray -> "${value.length()} items"
            value is JSONObject -> value.keys().asSequence().take(20).joinToString()
            else -> "set"
        }
        "${name.take(80)} = $display"
    }.orEmpty()
    return (query.map { "$it (query)" } + fields).joinToString("\n").take(2000)
}
