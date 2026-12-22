package dev.ai3d.pico

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowCatalogTest {
    @Test
    fun customerCatalogFiltersOperatorModelsAndPrioritizesStartingWorkflows() {
        val catalog = org.json.JSONArray(
            """[{"id":"face-rig"}, {"id":"blender","access":"operator_only"},
                {"id":"worldlabs2-generate","access":"operator_only_beta"}, {"id":"trellis-2"}]""",
        )
        assertEquals(listOf("trellis-2", "face-rig"), WorkflowCatalog.customerModels(catalog).map { it.id })
    }

    @Test
    fun multiviewFormRequiresFrontAndAnotherAngle() {
        val workflow = WorkflowCatalog.forModel(
            JSONObject().put("id", "tripo-p1-multiview").put("task", "multiview_to_3d"),
        )
        val front = "https://example.com/front.png"
        val left = "https://example.com/left.png"
        assertThrows(IllegalArgumentException::class.java) {
            WorkflowFields.build(workflow, mapOf("front" to front))
        }
        val body = WorkflowFields.build(workflow, mapOf("front" to front, "left" to left))
        val views = body.getJSONObject("input").getJSONArray("inputs")
        assertEquals(front, views.getJSONObject(0).getString("front"))
        assertEquals(left, views.getJSONObject(1).getString("left"))
    }

    private val image = "https://example.com/photo.png"
    private val jobId = "3f6c0e2e-6a3f-4f1e-9d0c-1b2a3c4d5e6f"

    @Test
    fun liveDefaultsStayOnServerUntilChanged() {
        val model = model("trellis-2", "image_to_3d").put("input_defaults", JSONObject()
            .put("resolution", 1024)
            .put("mesh_simplify", 0.95))
        val workflow = WorkflowCatalog.forModel(model)

        assertEquals("1024", WorkflowFields.values(workflow)["input.resolution"])
        assertEquals(FieldType.INTEGER, workflow.fields.first { it.id == "input.resolution" }.type)
        val body = WorkflowFields.build(workflow, mapOf("image_url" to image, "input.resolution" to "1536"))
        assertEquals("trellis-2", body.getString("model"))
        assertFalse(body.getBoolean("publish"))
        val input = body.getJSONObject("input")
        assertEquals(1536, input.getInt("resolution"))
        assertFalse(input.has("mesh_simplify"))
        assertEquals("/v2/jobs/quote", workflow.quotePath)
    }

    @Test
    fun specializedRoutesUseTheirOwnRequestShapes() {
        val views = WorkflowCatalog.forModel(model("image2worldviews", "image_to_world_views"))
        val face = WorkflowCatalog.forModel(model("splat-face-rig", "model_to_model")
            .put("endpoint", "/v2/splat-face-rig"))
        val rig = WorkflowCatalog.forModel(model("tripo-auto-rig", "model_to_model"))
        val world = WorkflowCatalog.forModel(model("worldlabs-draft", "world_generation"))

        assertEquals("/v2/image2worldviews/quote", views.quotePath)
        val viewsBody = WorkflowFields.build(views, mapOf("image_url" to image, "views" to "left\nright"))
        assertFalse(viewsBody.has("model"))
        assertEquals("right", viewsBody.getJSONArray("views").getString(1))
        assertTrue(face.isJob)
        assertNull(face.quotePath)
        assertEquals(setOf("source_job_id"), WorkflowFields.build(face, mapOf("source_job_id" to jobId)).keySet())
        assertEquals("/v2/auto-rig/quote", rig.quotePath)
        assertEquals("mixamo", WorkflowFields.build(rig, mapOf("source_job_id" to jobId, "spec" to "mixamo"))
            .getString("spec"))
        assertEquals("worldlabs-draft", WorkflowFields.build(world, mapOf("input.text_prompt" to "Garden"))
            .getString("model"))
    }

    @Test
    fun formRejectsMissingAndIncompatibleSources() {
        val rig = WorkflowCatalog.forModel(model("tripo-auto-rig", "model_to_model"))
        val text = WorkflowCatalog.forModel(model("tripo-p1-text", "text_to_3d"))
        val imageModel = WorkflowCatalog.forModel(model("trellis-2", "image_to_3d"))

        assertThrows(IllegalArgumentException::class.java) { WorkflowFields.build(rig, emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) {
            WorkflowFields.build(rig, mapOf("source_job_id" to jobId, "model_url" to "https://example.com/asset.glb"))
        }
        assertThrows(IllegalArgumentException::class.java) { WorkflowFields.build(text, emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) {
            WorkflowFields.build(imageModel, mapOf("image_url" to "http://example.com/photo.png"))
        }
    }

    @Test
    fun advancedRequestSupportsNewInputsAndKeepsSelectedModel() {
        val workflow = WorkflowCatalog.forModel(model("trellis-2", "image_to_3d"))
        val body = WorkflowFields.build(workflow, emptyMap(), """{"image_url":"$image","input":{"new_option":[1,2]}}""")

        assertEquals("trellis-2", body.getString("model"))
        assertEquals(2, body.getJSONObject("input").getJSONArray("new_option").length())
        assertThrows(IllegalArgumentException::class.java) {
            WorkflowFields.build(workflow, emptyMap(), """{"model":"worldlabs"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkflowFields.build(workflow, emptyMap(), """{"image_url":"$image"} trailing text""")
        }
    }

    @Test
    fun guideExamplesAddTypedFieldsWithoutSupplyingExampleValues() {
        val workflow = WorkflowCatalog.forModel(model("trellis-2", "image_to_3d"))
        val fence = "```"
        val guide = """
            ${fence}json
            {"model":"trellis-2","image_url":"$image","input":{"new_option":[1,2],"detail":4}}
            $fence
            ${fence}json
            {"model":"another-model","input":{"unrelated":true}}
            $fence
        """.trimIndent()
        val enhanced = WorkflowCatalog.withGuide(workflow, guide)

        assertEquals(FieldType.ARRAY, enhanced.fields.first { it.id == "input.new_option" }.type)
        assertEquals(FieldType.INTEGER, enhanced.fields.first { it.id == "input.detail" }.type)
        assertFalse(enhanced.fields.any { it.id == "input.unrelated" })
        assertFalse(WorkflowFields.build(enhanced, mapOf("image_url" to image)).has("input"))
    }

    @Test
    fun toolsUseOpenApiTypesAndCustomerRoutes() {
        val openApi = JSONObject("""
            {
              "paths": {
                "/v2/scenes": {"post": {"summary": "Compose scene", "requestBody": {
                  "content": {"application/json": {"schema": {"${'$'}ref": "#/components/schemas/Scene"}}}
                }}},
                "/v2/jobs/{job_id}": {"get": {"summary": "Get job", "parameters": [
                  {"name":"job_id","in":"path","required":true},
                  {"name":"authorization","in":"header"}
                ]}},
                "/v2/jobs/search": {"get": {"summary":"Search","parameters":[
                  {"name":"q","in":"query"},
                  {"name":"limit","in":"query","schema":{"type":"integer","default":50}}
                ]}},
                "/v2/admin/provider-keys": {"get": {"summary":"Provider keys"}},
                "/v2/tripo/generation/text-to-model": {"post": {"summary":"Provider generation"}}
              },
              "components": {"schemas": {"Scene":{
                "required":["objects"],
                "properties":{"objects":{"type":"array"},"floor_y":{"type":"number","default":0}}
              }}}
            }
        """.trimIndent())
        val workflows = WorkflowCatalog.parse(openApi).associateBy(Workflow::id)

        assertEquals(3, workflows.size)
        val scenes = workflows.getValue("POST /v2/scenes")
        assertFalse(scenes.isJob)
        assertTrue(scenes.fields.first { it.id == "objects" }.required)
        assertEquals(FieldType.ARRAY, scenes.fields.first { it.id == "objects" }.type)
        val read = workflows.getValue("GET /v2/jobs/{job_id}")
        assertTrue(read.requiresKey)
        assertEquals("/v2/jobs/$jobId", WorkflowFields.path(read, mapOf("job_id" to jobId)))
        assertThrows(IllegalArgumentException::class.java) { WorkflowFields.path(read, mapOf("job_id" to "..")) }
        val search = workflows.getValue("GET /v2/jobs/search")
        assertEquals("/v2/jobs/search?q=light%20%26%20shadow&limit=50",
            WorkflowFields.path(search, mapOf("q" to "light & shadow")))
    }

    private fun model(id: String, task: String) = JSONObject().put("id", id).put("task", task)
}
