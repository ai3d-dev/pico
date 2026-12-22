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
        if (overrideJson.isBlank()) validateSources(workflow, body)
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

    private fun fromFields(workflow: Workflow, values: Map<String, String>): JSONObject {
        val body = JSONObject()
        val input = JSONObject()
        val views = JSONArray()
        for (field in workflow.fields) {
            if (field.location == FieldLocation.PATH || field.location == FieldLocation.QUERY) continue
            val value = fieldValue(field, values)
            if (value.isEmpty()) {
                require(!field.required) { "Enter ${field.label.lowercase()}." }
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
            require(views.length() >= 2) { "Add at least one view alongside the front view." }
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
            "hy-motion-mixamo" -> require(input?.optBoolean("accepted") == true) {
                "Review and accept the model license before submitting."
            }
            "tripo-texture" -> if (has("model_url")) {
                require(input?.optJSONObject("texture_prompt")?.optString("text").orEmpty().isNotBlank()) {
                    "Add a text property to the texture prompt when using a public model URL."
                }
            }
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
            FieldType.URL -> {
                val uri = runCatching { URI(value) }.getOrNull()
                require(uri?.scheme.equals("https", ignoreCase = true) && uri?.host != null && uri.userInfo == null) {
                    "${field.label} must be an HTTPS URL."
                }
                value
            }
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
