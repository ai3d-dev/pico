package dev.ai3d.pico

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.net.URLEncoder

object WorkflowFields {
    fun values(workflow: Workflow): Map<String, String> = workflow.fields
        .filter { it.defaultValue.isNotEmpty() }
        .associate { it.id to it.defaultValue }

    // Partial drafts can be edited before every required input has been supplied.
    internal fun jsonSeed(workflow: Workflow, values: Map<String, String>): String {
        val body = fromFields(workflow, values, partial = true)
        workflow.modelId?.let { body.put("model", it) }
        if (workflow.publishDefault && !body.has("publish")) body.put("publish", false)
        return body.toString(2)
    }

    fun build(
        workflow: Workflow,
        values: Map<String, String>,
        overrideJson: String = "",
    ): JSONObject {
        val body = if (overrideJson.isBlank()) fromFields(workflow, values) else parseObject(overrideJson)
        workflow.modelId?.let { id ->
            require(!body.has("model") || body.optString("model") == id) { "The request model must match $id." }
            body.put("model", id)
        }
        if (workflow.publishDefault && !body.has("publish")) body.put("publish", false)
        if (workflow.path == "/v2/jobs/{job_id}/share" && workflow.method == "POST") {
            require(body.opt("public") is Boolean) { "Choose whether this job should be public." }
        }
        require(!body.has("publish") || body.opt("publish") is Boolean) { "Publish must be true or false." }
        validateUrls(body)
        body.optJSONObject("input")?.let(::validateUrls)
        validateSources(workflow, body)
        return body
    }

    fun path(workflow: Workflow, values: Map<String, String>): String {
        var path = workflow.path
        for (field in workflow.fields.filter { it.location == FieldLocation.PATH }) {
            val value = fieldValue(field, values)
            require(value.isNotEmpty()) { "Enter ${field.label.lowercase()}." }
            require(value != "." && value != "..") { "${field.label} must be a valid identifier." }
            path = path.replace("{${field.name}}", encode(value))
        }
        require('{' !in path && '}' !in path) { "The API route is missing a required identifier." }
        val query = workflow.fields.filter { it.location == FieldLocation.QUERY }.mapNotNull { field ->
            val value = fieldValue(field, values)
            if (value.isEmpty()) {
                require(!field.required) { "Enter ${field.label.lowercase()}." }
                null
            } else {
                val encoded = parseField(field, value)
                "${encode(field.name)}=${encode(encoded.toString())}"
            }
        }
        return if (query.isEmpty()) path else "$path?${query.joinToString("&")}"
    }

    private fun fromFields(workflow: Workflow, values: Map<String, String>, partial: Boolean = false): JSONObject {
        val body = JSONObject()
        val input = JSONObject()
        val views = JSONArray()
        for (field in workflow.fields) {
            if (field.location == FieldLocation.PATH || field.location == FieldLocation.QUERY) continue
            val value = fieldValue(field, values)
            if (value.isEmpty()) {
                require(partial || !field.required) { "Enter ${field.label.lowercase()}." }
                continue
            }
            if (!field.required && field.omitDefault && value == field.defaultValue) continue
            val parsed = parseField(field, value)
            when (field.location) {
                FieldLocation.INPUT -> input.put(field.name, parsed)
                FieldLocation.BODY -> body.put(field.name, parsed)
                FieldLocation.VIEW -> views.put(JSONObject().put(field.name, parsed))
                else -> Unit
            }
        }
        if (views.length() > 0) {
            require(partial || views.length() >= 2) { "Add at least one view alongside the front view." }
            input.put("inputs", views)
        }
        if (input.length() != 0) body.put("input", input)
        return body
    }

    private fun validateSources(workflow: Workflow, body: JSONObject) {
        val input = body.optJSONObject("input")
        fun has(field: String): Boolean =
            if (field.startsWith("input.")) input?.has(field.removePrefix("input.")) == true else body.has(field)

        val present = workflow.requireOneOf.count(::has)
        if (workflow.requireOneOf.isNotEmpty()) {
            val sourceLabels = workflow.fields.filter { it.id in workflow.requireOneOf }
                .joinToString(" or ") { it.label.lowercase() }
            require(present > 0) { "Enter ${sourceLabels}." }
            if (workflow.id == "pi4" || workflow.id == "tripo-edit-multiview" || "model_url" in workflow.requireOneOf) {
                require(present == 1) { "Enter only one source. Use $sourceLabels." }
            }
        }
        when (workflow.id) {
            "pi4" -> {
                require(!body.has("input") || input != null) { "Pi4 input must be an object." }
                val extra = input?.optJSONArray("image_urls")?.length() ?: 0
                val video = has("video_url")
                require(extra <= 4) { "Pi4 accepts up to four additional frames." }
                require(!video || input?.has("image_urls") != true) { "Use extra frames with an image, not a video." }
                require(input?.has("tracking") != true || input.opt("tracking") is Boolean) {
                    "Tracking must be true or false."
                }
                fun option(name: String, range: IntRange, fallback: Int): Int {
                    if (input?.has(name) != true) return fallback
                    val number = input.opt(name)
                    require((number is Int || number is Long) && number.toString().toIntOrNull() in range) {
                        "$name must be a whole number between ${range.first} and ${range.last}."
                    }
                    return number.toString().toInt()
                }
                val stride = option("stride", 1..60, 1)
                val limit = option("max_frames", 1..150, 150)
                val available = if (video) limit else minOf(limit, 1 + extra / stride)
                require(option("query_frame", 0..149, 0) < available) {
                    "The query frame must be within the sampled frames."
                }
                val tracking = input?.opt("tracking") as? Boolean ?: (video || extra > 0)
                require(!tracking || available >= 2) { "Tracking needs at least two sampled frames." }
            }
            "worldlabs", "worldlabs-draft" -> require(!(has("image_url") && has("input.world_prompt"))) {
                "Use either the image URL or the World Labs prompt object."
            }
            "fast-pan2" -> {
                if (input?.optString("prompt_mode") == "spatial-sweep") {
                    require(has("image_url")) { "Enter an image URL for spatial sweep." }
                } else {
                    require(has("input.prompt")) { "Enter a prompt." }
                }
            }
            "hy-motion-mixamo" -> require(input?.opt("accepted") == true) {
                "Review and accept the model license before submitting."
            }
            "tripo-texture" -> if (has("model_url")) {
                require(input?.optJSONObject("texture_prompt")?.optString("text").orEmpty().isNotBlank()) {
                    "Add a text property to the texture prompt when using a public model URL."
                }
            }
        }
    }

    private fun validateUrls(obj: JSONObject) {
        for (name in obj.keys()) {
            if (name.endsWith("_url")) validateUrl(obj.opt(name), WorkflowCatalog.label(name))
            if (!name.endsWith("_urls")) continue
            val urls = requireNotNull(obj.optJSONArray(name)) { "$name must be a list of HTTPS URLs." }
            for (index in 0 until urls.length()) validateUrl(urls.opt(index), "$name item ${index + 1}")
        }
    }

    private fun validateUrl(value: Any?, label: String) {
        val uri = (value as? String)?.let { runCatching { URI(it) }.getOrNull() }
        require(uri?.scheme.equals("https", ignoreCase = true) && uri?.host != null && uri.userInfo == null) {
            "$label must be an HTTPS URL without embedded credentials."
        }
    }

    private fun fieldValue(field: WorkflowField, values: Map<String, String>): String =
        (values[field.id] ?: field.defaultValue).trim()

    private fun parseField(field: WorkflowField, value: String): Any {
        if (field.options.isNotEmpty()) {
            val selected = field.options.firstOrNull { it.equals(value, ignoreCase = true) }
            require(selected != null) { "Choose a valid value for ${field.label.lowercase()}." }
            return selected
        }
        return when (field.type) {
            FieldType.TEXT, FieldType.MULTILINE -> value
            FieldType.URL -> value.also { validateUrl(it, field.label) }
            FieldType.BOOLEAN -> value.lowercase().toBooleanStrictOrNull()
                ?: throw IllegalArgumentException("${field.label} must be true or false.")
            FieldType.INTEGER -> value.toLongOrNull()
                ?: throw IllegalArgumentException("${field.label} must be a whole number.")
            FieldType.NUMBER -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw IllegalArgumentException("${field.label} must be a number.")
            FieldType.ARRAY -> parseArray(field, value)
            FieldType.OBJECT -> parseObject(value, field.label)
        }
    }

    private fun parseArray(field: WorkflowField, value: String): JSONArray {
        if (!value.startsWith("[") && field.name in lineListFields) {
            return JSONArray(value.lines().map(String::trim).filter(String::isNotEmpty))
        }
        return parseJson(value) as? JSONArray
            ?: throw IllegalArgumentException("${field.label} must be a JSON array.")
    }

    private fun parseObject(value: String, label: String = "Request body"): JSONObject =
        parseJson(value) as? JSONObject ?: throw IllegalArgumentException("$label must be a JSON object.")

    private fun parseJson(value: String): Any? = runCatching {
        val tokener = JSONTokener(value)
        val json = tokener.nextValue()
        if (tokener.nextClean() == '\u0000') json else null
    }.getOrNull()

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private val lineListFields = setOf(
        "animations", "assumptions", "image_urls", "reference_audio_urls", "reference_image_urls",
        "reference_video_urls", "tags", "views",
    )
}
