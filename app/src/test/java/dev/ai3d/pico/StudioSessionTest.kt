package dev.ai3d.pico

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StudioSessionTest {
    private class Store(var saved: String? = null) : CredentialStore {
        var unreadable = false
        var failWrite = false
        var beforeWrite = {}

        override fun load(): String? {
            if (unreadable) throw IOException()
            return saved
        }

        override fun save(key: String) = write(key)
        override fun clear() = write(null)
        private fun write(key: String?) {
            beforeWrite()
            if (failWrite) throw IOException()
            saved = key
            unreadable = false
        }
    }

    private suspend fun StudioSession.login(key: String) = connect(key, true, {}, {})
    private fun StudioSession.privateTarget() = PreviewTarget(File("private.glb"), "Private", active().previewOwner)

    @Test fun validationCancelsWithoutChangingStorage() = runBlocking {
        val store = Store("first")
        val session = StudioSession(store)
        session.restore()
        val validation = launch(start = CoroutineStart.UNDISPATCHED) {
            session.connect("second", true, { awaitCancellation() }, { fail() })
        }
        validation.cancelAndJoin()
        assertEquals("first", store.saved)
        assertEquals(store.saved, session.active().value)
    }

    @Test fun cancellationDuringWriteCompletesBothStorageAndPublication() = runBlocking {
        val store = Store()
        val session = StudioSession(store)
        session.restore()
        for (key in listOf("first", "second", null)) {
            val started = CompletableDeferred<Unit>()
            val finish = CountDownLatch(1)
            store.beforeWrite = {
                started.complete(Unit)
                check(finish.await(5, TimeUnit.SECONDS))
            }
            val commit = launch {
                if (key == null) session.disconnect(session.connection.value.serial) else session.login(key)
            }
            started.await()
            commit.cancel()
            finish.countDown()
            commit.join()
            assertEquals(key, store.saved)
            assertEquals(key != null, session.connection.value.connected)
            val restarted = StudioSession(store)
            restarted.restore()
            assertEquals(key != null, restarted.connection.value.connected)
            if (key != null) {
                assertEquals(key, session.active().value)
                assertEquals(key, restarted.active().value)
                assertFalse(restarted.connection.value.verified)
            }
        }
    }

    @Test fun disconnectSupersedesAnEarlierValidation() = runBlocking {
        val store = Store("first")
        val session = StudioSession(store)
        session.restore()
        val validated = CompletableDeferred<Unit>()
        val replacement = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { session.connect("second", true, { validated.await() }, { fail() }) }
        }
        session.disconnect(session.connection.value.serial)
        validated.complete(Unit)
        assertTrue(replacement.await().exceptionOrNull() is CredentialError)
        assertFalse(session.connection.value.connected)
        assertNull(store.saved)
    }

    @Test fun storageErrorsLeaveAnEraseActionAndNoActiveKey() = runBlocking {
        val store = Store("damaged").apply { unreadable = true }
        val session = StudioSession(store)
        session.restore()
        fun assertErasable() {
            assertTrue(session.connection.value.remembered)
            assertNotNull(session.connection.value.notice)
            assertFalse(session.connection.value.connected)
            assertThrows(IllegalStateException::class.java) { session.active() }
        }
        assertErasable()
        store.failWrite = true
        session.disconnect(session.connection.value.serial)
        assertErasable()
        assertTrue(runCatching { session.login("new") }.exceptionOrNull() is CredentialError)
        assertErasable()
        store.failWrite = false
        session.disconnect(session.connection.value.serial)
        assertFalse(session.connection.value.remembered)
        assertNull(session.connection.value.notice)
        assertNull(store.saved)
    }

    @Test fun privatePreviewDoesNotSurviveReplacementRestorationOrLateResults() = runBlocking {
        val store = Store("first")
        val session = StudioSession(store)
        session.restore()
        val old = session.privateTarget()
        session.selectPreview(old)
        val restarted = StudioSession(store)
        restarted.restore()
        assertNull(restarted.connection.value.preview)
        assertThrows(CancellationException::class.java) { restarted.selectPreview(old) }
        val finish = CompletableDeferred<Unit>()
        val late = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { session.authenticated { finish.await(); old } }
        }
        val rejection = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { session.authenticated<Unit> { finish.await(); throw ApiException(401, "Rejected") } }
        }
        session.login("second")
        finish.complete(Unit)
        assertTrue(late.await().exceptionOrNull() is CancellationException)
        assertTrue(rejection.await().exceptionOrNull() is ApiException)
        assertThrows(CancellationException::class.java) { session.selectPreview(old) }
        assertEquals("second", session.active().value)
        assertNull(session.connection.value.preview)
        session.selectPreview(session.privateTarget())
        session.disconnect(session.connection.value.serial)
        assertNull(session.connection.value.preview)
        val sample = PreviewTarget(File("sample.glb"), "Sample", null)
        session.selectPreview(sample)
        session.login("first")
        session.disconnect(session.connection.value.serial)
        assertEquals(sample, session.connection.value.preview)
    }

    @Test fun failedCheckInvalidatesVerificationAnd401RevokesAccess() = runBlocking {
        val store = Store("saved")
        val session = StudioSession(store)
        session.restore()
        assertFalse(session.connection.value.verified)
        session.authenticated(checkAccount = true) { Unit }
        assertTrue(session.connection.value.verified)
        runCatching { session.authenticated<Unit>(checkAccount = true) { throw IOException() } }
        assertFalse(session.connection.value.verified)
        assertTrue(session.connection.value.connected)
        session.selectPreview(session.privateTarget())
        runCatching { session.authenticated<Unit> { throw ApiException(401, "Rejected") } }
        assertFalse(session.connection.value.connected)
        assertNotNull(session.connection.value.notice)
        assertNull(session.connection.value.preview)
    }
}
