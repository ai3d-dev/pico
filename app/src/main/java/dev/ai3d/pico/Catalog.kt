package dev.ai3d.pico

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class FieldType { TEXT, MULTILINE, URL, BOOLEAN, INTEGER, NUMBER, ARRAY, OBJECT }
enum class FieldLocation { BODY, INPUT, PATH, QUERY, VIEW }

data class WorkflowField(
    val name: String,
    val label: String,
    val type: FieldType = FieldType.TEXT,
    val required: Boolean = false,
    val defaultValue: String = "",
    val options: List<String> = emptyList(),
    val hint: String = "",
    val location: FieldLocation = FieldLocation.BODY,
    val omitDefault: Boolean = false,
) {
    val id: String
        get() = if (location == FieldLocation.INPUT) "input.$name" else name
}

data class Workflow(
    val id: String,
    val title: String,
    val description: String = "",
    val task: String = "",
    val provider: String = "",
    val method: String = "POST",
    val path: String = "/v2/jobs",
    val fields: List<WorkflowField> = emptyList(),
    val modelId: String? = null,
    val quotePath: String? = null,
    val requiresKey: Boolean = true,
    val isJob: Boolean = false,
    val beta: Boolean = false,
    val access: String = "",
    val sourceModels: List<String> = emptyList(),
    val guideUrl: String? = null,
    val publishDefault: Boolean = false,
    val requireOneOf: Set<String> = emptySet(),
)

object WorkflowCatalog {
    private val startingModels = listOf("trellis-2", "tripo-p1-text", "worldlabs", "tripo-auto-rig")

    fun customerModels(models: JSONArray): List<Workflow> = objects(models)
        .filter { it.optString("id").isNotBlank() && !it.optString("access").startsWith("operator_only") }
        .map(::forModel)
        .sortedBy { startingModels.indexOf(it.id).takeIf { index -> index >= 0 } ?: startingModels.size }

    private val quoteRoutes = setOf("/v2/jobs", "/v2/auto-rig", "/v2/anigen", "/v2/worldlabs", "/v2/image2worldviews")
    private val implicitModelRoutes = setOf("/v2/face-rig", "/v2/splat-face-rig", "/v2/image2worldviews", "/v2/auto-rig")
    private val modelRoutes = quoteRoutes + implicitModelRoutes
    private val routesAcceptingPublish = setOf(
        "/v2/jobs", "/v2/anigen", "/v2/worldlabs", "/v2/image2worldviews", "/v2/face-rig",
        "/v2/face-studio/jobs", "/v2/scenes",
    )
    private val toolRoutes = setOf(
        "/v2/auto-rig", "/v2/anigen", "/v2/anigen/animations", "/v2/rig-check",
        "/v2/worldlabs", "/v2/image2worldviews", "/v2/image2worldviews/{job_id}/debug",
        "/v2/face-rig/capabilities", "/v2/splat-face-rig/capabilities", "/v2/face-studio/jobs",
        "/v2/scenes", "/v2/scenes/{scene_id}", "/v2/scenes/{scene_id}/manifest",
        "/v2/account", "/v2/account/creations", "/v2/account/promotions/redeem",
        "/v2/account/viewern-sets", "/v2/account/viewern-sets/{set_id}",
        "/v2/billing/packages", "/v2/billing/plan", "/v2/billing/prices",
        "/v2/jobs/search", "/v2/jobs/{job_id}", "/v2/jobs/{job_id}/metadata",
        "/v2/jobs/{job_id}/share", "/v2/jobs/{job_id}/input",
        "/v2/jobs/{job_id}/webhook", "/v2/jobs/{job_id}/webhook/retry",
        "/v2/viewer/{job_id}",
    )
    private val toolTitles = mapOf(
        "/v2/account" to "Account and credits",
        "/v2/anigen" to "AniGen with automatic settings",
        "/v2/auto-rig" to "Automatic rigging",
        "/v2/face-rig/capabilities" to "Face rig capabilities",
        "/v2/splat-face-rig/capabilities" to "Splat face rig capabilities",
        "/v2/face-studio/jobs" to "Face Studio",
        "/v2/image2worldviews" to "Generate alternate views",
        "/v2/rig-check" to "Check whether a model can be rigged",
        "/v2/scenes" to "Compose a scene",
        "/v2/scenes/{scene_id}" to "Read a scene",
        "/v2/scenes/{scene_id}/manifest" to "Read a public scene manifest",
        "/v2/worldlabs" to "Generate a World Labs scene",
    )

    fun forModel(model: JSONObject): Workflow {
        val id = model.getString("id")
        val task = model.optString("task")
        val provider = model.optString("provider")
        val path = model.optString("endpoint").takeIf { it in modelRoutes } ?: when (id) {
            "tripo-auto-rig" -> "/v2/auto-rig"
            "worldlabs", "worldlabs-draft" -> "/v2/worldlabs"
            "image2worldviews" -> "/v2/image2worldviews"
            else -> "/v2/jobs"
        }
        val basics = modelFields(id, task)
        val defaults = if (path in implicitModelRoutes) null else model.optJSONObject("input_defaults")
        val fields = basics.map { field ->
            if (field.location == FieldLocation.INPUT && field.defaultValue.isEmpty() && (id != "pi4" || field.name != "tracking")) {
                field.copy(defaultValue = defaultText(defaults?.opt(field.name)), omitDefault = true)
            } else {
                field
            }
        } + defaults?.keys()?.asSequence()
            ?.filter { name -> basics.none { it.location == FieldLocation.INPUT && it.name == name } }
            ?.map { name ->
                val value = defaults.opt(name)
                input(name, typeFromValue(name, value), defaultValue = defaultText(value)).copy(omitDefault = true)
            }?.toList().orEmpty()
        return Workflow(
            id = id,
            title = id,
            description = model.optString("description"),
            task = task,
            provider = provider,
            path = path,
            fields = fields,
            modelId = id.takeUnless { path in implicitModelRoutes },
            quotePath = quotePath(path),
            isJob = true,
            beta = model.optBoolean("beta"),
            access = model.optString("access"),
            sourceModels = strings(model.optJSONArray("source_models")),
            guideUrl = id.takeIf { it.matches(Regex("[a-z0-9-]+")) }?.let { "https://api.ai3d.dev/v2/models/$it/llm.txt" },
            publishDefault = path in routesAcceptingPublish,
            requireOneOf = when (id) {
                "pi4" -> setOf("image_url", "video_url")
                "tripo-edit-multiview" -> setOf("image_url", "source_job_id")
                "tripo-smartsegment-model", "tripo-retarget", "anigen-mixamo-retarget" -> emptySet()
                "worldlabs", "worldlabs-draft" -> setOf("image_url", "input.text_prompt", "input.world_prompt")
                "rodin-v25" -> setOf("image_url", "input.prompt", "input.image_urls")
                else -> if (task == "model_to_model" && basics.any { it.name == "model_url" }) {
                    setOf("source_job_id", "model_url")
                } else {
                    emptySet()
                }
            },
        )
    }

    fun parse(openApi: JSONObject): List<Workflow> {
        val paths = openApi.optJSONObject("paths") ?: return emptyList()
        return paths.keys().asSequence().filter { it in toolRoutes }
            .flatMap { path ->
                val pathItem = paths.getJSONObject(path)
                sequenceOf("get", "post", "patch", "delete").mapNotNull { method ->
                    val operation = pathItem.optJSONObject(method) ?: return@mapNotNull null
                    parseTool(openApi, path, method.uppercase(Locale.ROOT), pathItem, operation)
                }
            }.sortedBy { it.title }.toList()
    }

    /**
     * Infer optional settings from documented requests for this model. Examples help
     * identify field types but are never submitted as values.
     */
    fun withGuide(workflow: Workflow, guide: String): Workflow {
        val modelId = workflow.modelId ?: return workflow
        val examples = jsonCodeBlock.findAll(guide).mapNotNull { block ->
            runCatching { JSONObject(block.groupValues[1]) }.getOrNull()
        }.filter { it.optString("model") == modelId }
        val names = workflow.fields.mapTo(mutableSetOf(), WorkflowField::id)
        val additionalFields = mutableListOf<WorkflowField>()
        for (example in examples) {
            val options = example.optJSONObject("input") ?: continue
            for (name in options.keys()) {
                if (name == "inputs" && workflow.fields.any { it.location == FieldLocation.VIEW }) continue
                val field = input(name, typeFromValue(name, options.opt(name)))
                if (names.add(field.id)) additionalFields += field
            }
        }
        return workflow.copy(fields = workflow.fields + additionalFields)
    }

    private fun parseTool(
        root: JSONObject,
        path: String,
        method: String,
        pathItem: JSONObject,
        operation: JSONObject,
    ): Workflow {
        val parameters = objects(pathItem.optJSONArray("parameters")) + objects(operation.optJSONArray("parameters"))
        val parameterFields = parameters.mapNotNull { parameter ->
            val name = parameter.optString("name")
            val location = when (parameter.optString("in")) {
                "path" -> FieldLocation.PATH
                "query" -> FieldLocation.QUERY
                else -> return@mapNotNull null
            }
            toField(name, parameter.optJSONObject("schema") ?: JSONObject(), parameter.optBoolean("required"), location)
        }
        val requestSchema = operation.optJSONObject("requestBody")?.optJSONObject("content")
            ?.optJSONObject("application/json")?.optJSONObject("schema")
        val schema = resolve(root, requestSchema)
        val properties = schema?.optJSONObject("properties")
        val requiredFields = strings(schema?.optJSONArray("required"))
        val bodyFields = properties?.keys()?.asSequence()
            ?.filter { it != "webhook_secret" && (it != "publish" || path == "/v2/scenes") }
            ?.map { name ->
                toField(name, resolve(root, properties.optJSONObject(name)) ?: JSONObject(), name in requiredFields, FieldLocation.BODY)
            }?.toList().orEmpty()
        val isJob = method == "POST" && path in setOf(
            "/v2/auto-rig", "/v2/anigen", "/v2/worldlabs", "/v2/image2worldviews", "/v2/face-studio/jobs",
        )
        return Workflow(
            id = "$method $path",
            title = toolTitles[path] ?: operation.optString("summary", label(path.substringAfterLast('/'))),
            description = operation.optString("description"),
            method = method,
            path = path,
            fields = (parameterFields + bodyFields).distinctBy { it.id },
            quotePath = quotePath(path),
            requiresKey = parameters.any { it.optString("name").equals("authorization", ignoreCase = true) },
            isJob = isJob,
            publishDefault = path in routesAcceptingPublish,
            requireOneOf = when (path) {
                "/v2/auto-rig", "/v2/rig-check" -> setOf("source_job_id", "model_url")
                else -> emptySet()
            },
        )
    }

    private fun modelFields(id: String, task: String): List<WorkflowField> {
        val image = bodyUrl("image_url", required = true)
        val video = bodyUrl("video_url", required = true)
        val model = bodyUrl("model_url")
        val job = WorkflowField("source_job_id", "Source job ID")
        val prompt = input("prompt", FieldType.MULTILINE, required = true)
        val imageList = input("image_urls", FieldType.ARRAY, hint = "Enter one HTTPS image URL per line or a JSON array.")
        val references = listOf("image", "video", "audio").map { kind ->
            input("reference_${kind}_urls", FieldType.ARRAY, hint = "Enter one HTTPS URL per line or a JSON array.")
        }
        val animations = input("animations", FieldType.ARRAY, required = true, hint = "Enter one animation ID per line or a JSON array.")
        return when (id) {
            "face-rig", "splat-face-rig" -> listOf(job.copy(required = true))
            "tripo-auto-rig" -> listOf(
                job, model,
                WorkflowField("spec", "Rig specification", defaultValue = "tripo", options = listOf("tripo", "mixamo")),
                WorkflowField("out_format", "Output format", defaultValue = "glb", options = listOf("glb", "fbx")),
                WorkflowField("include_default_animations", "Include default animations", FieldType.BOOLEAN, defaultValue = "false"),
            )
            "tripo-p1-multiview" -> listOf("front", "left", "back", "right").map { view ->
                WorkflowField(
                    view, "${label(view)} view", FieldType.URL, required = view == "front",
                    hint = if (view == "front") "Use the same object in the front view and at least one other view." else "",
                    location = FieldLocation.VIEW,
                )
            } + input("face_limit", FieldType.INTEGER)
            "tripo-edit-multiview" -> listOf(
                image.copy(required = false), job,
                input("prompts", FieldType.ARRAY, required = true, hint = """Enter a JSON array such as [{"view":"front","prompt":"Change the shirt color."}]."""),
            )
            "tripo-convert" -> listOf(job, model, input("format", required = true, defaultValue = "GLTF", options = listOf("GLTF", "FBX", "USDZ", "OBJ", "STL", "3MF")))
            "tripo-texture" -> listOf(job, model, input("texture_prompt", FieldType.OBJECT, hint = "Required for a public model URL. Include a text property."))
            "tripo-retopology" -> listOf(job, model, input("face_limit", FieldType.INTEGER), input("quad", FieldType.BOOLEAN))
            "tripo-retarget", "anigen-mixamo-retarget" -> listOf(job.copy(required = true), animations)
            "mixamo-rig-retarget" -> listOf(job, model, animations)
            "anigen-weight-transfer" -> listOf(job, model, input("anigen_job_id", required = true))
            "tripo-smartsegment-model" -> listOf(
                model.copy(required = true),
                input("transform", FieldType.ARRAY, required = true, defaultValue = "[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]"),
                input("granularity"), input("hint"),
            )
            "tripo-smartsegment-image" -> listOf(image, input("granularity"), input("hint"))
            "image2worldviews" -> listOf(
                image, WorkflowField("views", "Views", FieldType.ARRAY, hint = "Enter left, right, up, down, forward, or back, one per line."),
            )
            "pi4" -> listOf(image.copy(required = false), video.copy(required = false),
                imageList.copy(hint = "For an image sequence, enter up to four more HTTPS frame URLs, one per line."),
                input("tracking", FieldType.BOOLEAN, hint = "The automatic setting tracks video and multi-image input."))
            "rodin-v25" -> listOf(image.copy(required = false), prompt.copy(required = false), imageList)
            "worldlabs", "worldlabs-draft" -> listOf(
                image.copy(required = false), input("text_prompt", FieldType.MULTILINE), input("world_prompt", FieldType.OBJECT),
            )
            "hy-motion-mixamo" -> listOf(
                prompt, input("accepted", FieldType.BOOLEAN, required = true, defaultValue = "false",
                    hint = "Enable after reviewing the model license and confirming use is within the licensed territory."),
            )
            "fast-pan2" -> listOf(
                prompt.copy(required = false), image.copy(required = false),
                input("prompt_mode", defaultValue = "rewrite", options = listOf("rewrite", "openai", "openai-astra", "raw", "spatial-sweep")),
                input("seconds", FieldType.INTEGER),
            )
            "sam3-image", "sam3-meta", "flux-2-klein-realtime", "flux-3-klein-edit" -> listOf(image, prompt)
            "sam2-image" -> listOf(image, input("prompts", FieldType.ARRAY), input("box_prompts", FieldType.ARRAY))
            "h3-max-3d-to-video" -> listOf(video)
            else -> when (task) {
                "image_to_video" -> listOf(image, prompt)
                "video_to_video" -> listOf(video, prompt.copy(required = id != "eden-live-5b-video"))
                "reference_to_video" -> listOf(prompt) + references
                "model_to_model" -> listOf(job, model)
                "video_to_3d" -> listOf(video)
                "text_to_3d", "text_to_image", "text_to_video", "text_to_motion" -> listOf(prompt)
                "image_to_3d", "image_to_multiview", "image_to_world_views" -> listOf(image)
                "image_to_image" -> listOf(image) + if (id in setOf("hyworld-pano-wb", "worldgen-image-to-panorama")) {
                    listOf(prompt.copy(required = false))
                } else {
                    emptyList()
                }
                else -> emptyList()
            }
        }
    }

    private fun bodyUrl(name: String, required: Boolean = false) =
        WorkflowField(name, label(name), FieldType.URL, required)

    private fun input(
        name: String,
        type: FieldType = FieldType.TEXT,
        required: Boolean = false,
        defaultValue: String = "",
        options: List<String> = emptyList(),
        hint: String = "",
    ) = WorkflowField(name, label(name), type, required, defaultValue, options, hint, FieldLocation.INPUT)

    private fun toField(
        name: String,
        schema: JSONObject,
        required: Boolean,
        location: FieldLocation,
    ): WorkflowField {
        val typed = objects(schema.optJSONArray("anyOf")).firstOrNull { it.optString("type") != "null" } ?: schema
        val type = when (typed.optString("type")) {
            "array" -> FieldType.ARRAY
            "object" -> FieldType.OBJECT
            "boolean" -> FieldType.BOOLEAN
            "integer" -> FieldType.INTEGER
            "number" -> FieldType.NUMBER
            else -> when {
                typed.optString("format") == "uri" || name.endsWith("_url") -> FieldType.URL
                name in setOf("description", "prompt", "input") -> FieldType.MULTILINE
                else -> FieldType.TEXT
            }
        }
        return WorkflowField(
            name, if (location == FieldLocation.QUERY && name == "q") "Search terms" else label(name),
            type, required, defaultText(schema.opt("default")),
            options = strings(typed.optJSONArray("enum")),
            hint = typed.optString("description").takeUnless { name == "input" }.orEmpty(),
            location = location,
            omitDefault = true,
        )
    }

    private fun resolve(root: JSONObject, schema: JSONObject?): JSONObject? {
        val ref = schema?.optString("\$ref").orEmpty()
        if (!ref.startsWith("#/components/schemas/")) return schema
        return root.optJSONObject("components")?.optJSONObject("schemas")?.optJSONObject(ref.substringAfterLast('/'))
    }

    fun label(name: String): String = name.split('_', '-').filter { it.isNotEmpty() }.joinToString(" ") { word ->
        when (word.lowercase(Locale.ROOT)) {
            "id", "url", "urls", "glb", "rgbd", "pbr", "api", "fps", "3d", "2d" -> word.uppercase(Locale.ROOT)
            else -> word
        }
    }.replaceFirstChar { it.uppercaseChar() }

    private fun quotePath(path: String): String? = if (path in quoteRoutes) "$path/quote" else null

    private fun typeFromValue(name: String, value: Any?): FieldType = when (value) {
        is Boolean -> FieldType.BOOLEAN
        is Int, is Long -> FieldType.INTEGER
        is Number -> FieldType.NUMBER
        is JSONArray -> FieldType.ARRAY
        is JSONObject -> FieldType.OBJECT
        else -> when {
            name == "seed" -> FieldType.INTEGER
            name.endsWith("_url") -> FieldType.URL
            name.endsWith("prompt") -> FieldType.MULTILINE
            else -> FieldType.TEXT
        }
    }

    private fun defaultText(value: Any?): String = value?.takeUnless { it === JSONObject.NULL }?.toString().orEmpty()

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else List(array.length()) { array.getString(it) }

    private fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else List(array.length()) { array.optJSONObject(it) }.filterNotNull()

    private val jsonCodeBlock = Regex("```json\\s*\\n(.*?)\\n```", RegexOption.DOT_MATCHES_ALL)
}
