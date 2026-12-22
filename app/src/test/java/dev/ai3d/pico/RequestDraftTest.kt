package dev.ai3d.pico

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RequestDraftTest {
    private val job = WorkflowField("job_id", "Job ID", location = FieldLocation.PATH)
    private val shared = WorkflowField("public", "Public", FieldType.BOOLEAN, required = true)
    private val share = Workflow("share", "Change sharing", path = "/v2/jobs/{job_id}/share", fields = listOf(job, shared))
    private val pi4 = WorkflowCatalog.forModel(JSONObject("""{"id":"pi4"}"""))
    private val image = "https://example.com/frame.jpg"
    private val frames = "input.image_urls"

    @Test fun jsonFollowsTheCurrentJobAndVisibility() {
        val first = RequestDraft(mapOf("job_id" to "A", "public" to "true")).openJson(share)
        val (path, body) = first.prepare(share)
        assertEquals("/v2/jobs/A/share", path)
        assertEquals("Make job public", share.confirmation(body).action)
        assertTrue(share.confirmation(body).publishes)
        val next = first.useForm().update(job, "B").update(shared, "false").openJson(share)
        val (newPath, newBody) = next.prepare(share)
        assertEquals("/v2/jobs/B/share", newPath)
        assertFalse(newBody!!.getBoolean("public"))
        assertEquals("Make job private", share.confirmation(newBody).action)
        assertThrows(IllegalStateException::class.java) { first.update(job, "B") }
        assertThrows(IllegalStateException::class.java) {
            first.copy(values = first.values + ("job_id" to "B")).prepare(share)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RequestDraft(emptyMap()).openJson(share)
        }
    }

    @Test fun jsonEditsRequireExplicitDiscardAndNeverReappear() {
        val text = WorkflowCatalog.forModel(JSONObject("""{"id":"tripo-p1-text","task":"text_to_3d"}"""))
        val first = RequestDraft(mapOf("input.prompt" to "cat")).openJson(text)
        val manual = first.copy(json = """{"input":{"prompt":"bird"},"publish":true}""")
        assertTrue(text.confirmation(manual.prepare(text).second).publishes)
        assertThrows(IllegalStateException::class.java) { manual.useForm() }
        assertThrows(IllegalArgumentException::class.java) { manual.copy(json = "").prepare(text) }
        val dog = manual.useForm(discardEdits = true).update(text.fields.first { it.name == "prompt" }, "dog")
        val body = dog.openJson(text).prepare(text).second!!
        assertEquals("dog", body.getJSONObject("input").getString("prompt"))
        assertFalse(body.getBoolean("publish"))
    }

    @Test fun partialJsonKeepsFormValuesAndStillNeedsRequiredFields() {
        val incomplete = RequestDraft(mapOf("job_id" to "A")).openJson(share)
        assertEquals(0, JSONObject(incomplete.json!!).length())
        assertThrows(IllegalArgumentException::class.java) { incomplete.prepare(share) }
        val completed = incomplete.copy(json = """{"public":false}""")
        assertFalse(completed.prepare(share).second!!.getBoolean("public"))
        val partial = RequestDraft(mapOf("input.image_urls" to image)).openJson(pi4)
        val body = JSONObject(partial.json!!)
        assertEquals("pi4", body.getString("model"))
        assertEquals(image, body.getJSONObject("input").getJSONArray("image_urls").getString(0))
        assertThrows(IllegalArgumentException::class.java) { partial.prepare(pi4) }
    }

    @Test fun scenesAndSharingRequireBooleanVisibility() {
        val scene = Workflow("scene", "Compose", path = "/v2/scenes", publishDefault = true)
        assertEquals("Create private scene", scene.confirmation(WorkflowFields.build(scene, emptyMap())).action)
        val published = WorkflowFields.build(scene, emptyMap(), """{"publish":true}""")
        assertEquals("Publish scene", scene.confirmation(published).action)
        listOf("{}", """{"public":"true"}""", """{"public":null}""").forEach {
            assertThrows(IllegalArgumentException::class.java) { WorkflowFields.build(share, emptyMap(), it) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkflowFields.build(scene, emptyMap(), """{"publish":"false"}""")
        }
    }

    @Test fun validatesPi4FramesAndSamplingInBothModes() {
        val still = mapOf("image_url" to image)
        val video = mapOf("video_url" to image)
        val extras = List(4) { image }.joinToString("\n")
        WorkflowFields.build(pi4, still)
        WorkflowFields.build(pi4, video)
        WorkflowFields.build(pi4, still + (frames to extras))
        listOf(still + ("input.tracking" to "true"), video + (frames to image),
            still + (frames to "$extras\n$image"), still + (frames to "http://example.com/f"),
            still + (frames to """["https://user@example.com/"]""")).forEach {
            assertThrows(IllegalArgumentException::class.java) { WorkflowFields.build(pi4, it) }
        }
        for (input in listOf("""{"tracking":true}""", """{"tracking":"false"}""", """{"image_urls":[123]}""",
            """{"image_urls":["$image"],"stride":2}""", """{"stride":0}""", """{"query_frame":1}""",
            """{"max_frames":1.5}""", """{"image_urls":["$image"],"max_frames":1}""")) {
            assertThrows(IllegalArgumentException::class.java) {
                WorkflowFields.build(pi4, emptyMap(), """{"image_url":"$image","input":$input}""")
            }
        }
    }

    @Test fun rawMotionNeedsRealAcceptanceAndListsNeedHttps() {
        val motion = WorkflowCatalog.forModel(JSONObject("""{"id":"hy-motion-mixamo"}"""))
        for (value in listOf("false", "null", "\"true\"")) {
            assertThrows(IllegalArgumentException::class.java) {
                WorkflowFields.build(motion, emptyMap(), """{"input":{"prompt":"dance","accepted":$value}}""")
            }
        }
        WorkflowFields.build(motion, emptyMap(), """{"input":{"prompt":"dance","accepted":true}}""")
        assertThrows(IllegalArgumentException::class.java) {
            WorkflowFields.build(motion, emptyMap(), """{"input":{"accepted":true,"reference_audio_urls":["bad"]}}""")
        }
    }

    @Test fun faceStudioUsesEffectiveModelAndOnlyOptionalPricesCanFail() {
        val face = Workflow("POST /v2/face-studio/jobs", "Face", path = "/v2/face-studio/jobs",
            fields = listOf(WorkflowField("model", "Model", defaultValue = "rodin-v2", omitDefault = true)))
        assertEquals("rodin-v2", face.priceModel(WorkflowFields.build(face, emptyMap())))
        assertEquals("other", face.priceModel(JSONObject("""{"model":"other"}""")))
        runBlocking {
            val price = optionalPrice("rodin-v2") { JSONArray("""[{"model":"rodin-v2"}]""") }
            assertEquals("rodin-v2", price?.optString("model"))
            assertNull(optionalPrice("other") { throw IOException() })
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { optionalPrice("any") { throw CancellationException() } }
        }
    }

    @Test fun summaryHidesSignedUrlsSecretsAndQueryValues() {
        val summary = parameterSummary("/v2/sample?code=secret", JSONObject(
            """{"model":"pi4","image_url":"$image?signature=secret","webhook_secret":"secret"}"""))
        assertTrue(summary.contains("pi4"))
        assertFalse(summary.contains("=secret"))
        assertFalse(summary.contains("= secret"))
        assertFalse(summary.contains(image))
    }
}
