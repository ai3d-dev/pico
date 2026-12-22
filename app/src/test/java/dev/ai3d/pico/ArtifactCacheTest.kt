package dev.ai3d.pico

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtifactCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun startupSweepsOnlyAbandonedTransfersAndExpiredPreviews() {
        val previews = temp.newFolder("previews")
        val sample = temp.newFolder("spatial-samples")
        val remove = listOf(
            File(previews, ".ai3d-123.part"), File(previews, "old.glb"),
            File(temp.root, "export-321.tmp"), File(temp.root, ".ai3d-456.part"), File(sample, "field-camera-321.tmp"),
        )
        val keep = listOf(File(previews, "fresh.glb"), File(temp.root, "other.tmp"), File(sample, "field-camera-v1.glb"))
        (remove + keep).forEach { it.writeText("test") }
        assertTrue(remove[1].setLastModified(1))
        ArtifactCache(temp.root).sweep()
        assertTrue(remove.none(File::exists))
        assertTrue(keep.all(File::exists))
    }

    @Test fun parallelPreviewsStayWithinBudgetAndReuseCacheHits() = runBlocking {
        val cache = ArtifactCache(temp.root, fileLimit = 8)
        var transfers = 0
        var active = 0
        val previews = File(temp.root, "previews")
        listOf("a", "a", "b", "c", "d", "e").map { name ->
            launch {
                cache.preview(name, { target, limit ->
                    transfers++
                    assertEquals(1, ++active)
                    delay(10)
                    assertEquals(8L, limit)
                    target.writeBytes(ByteArray(8))
                    assertTrue(previews.listFiles()!!.sumOf { it.length() } <= 16)
                    active--
                }) { assertEquals(8L, it.length()) }
            }
        }.joinAll()
        assertEquals(5, transfers)
    }

    @Test fun lowStorageCapsTheTransferBeforeWriting() = runBlocking {
        var free = 5L
        val cache = ArtifactCache(temp.root, fileLimit = 8) { free }
        cache.preview("a", { _, limit -> assertEquals(5L, limit) }) {}
        free = 0
        val failure = runCatching { cache.preview("b", { _, _ -> fail("No space for transfer") }) {} }
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
    }

    @Test fun cancellationDoesNotReleaseSpaceBeforeTheWriterCloses() = runBlocking {
        val cache = ArtifactCache(temp.root, fileLimit = 8)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var secondStarted = false
        val first = launch {
            cache.preview("first", { _, _ ->
                started.complete(Unit)
                finish.await()
            }) { fail("A cancelled preview should never be displayed") }
        }
        started.await()
        first.cancel()
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.preview("second", { _, _ -> secondStarted = true }) { }
        }
        assertFalse(secondStarted)
        finish.complete(Unit)
        joinAll(first, second)
        assertTrue(secondStarted)
    }
}
