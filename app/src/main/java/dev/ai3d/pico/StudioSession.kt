package dev.ai3d.pico

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal interface CredentialStore {
    fun load(): String?
    fun save(key: String)
    fun clear()
}

internal class PreviewOwner
internal data class PreviewTarget(val file: File, val title: String, val owner: PreviewOwner?)

internal data class Connection(
    val serial: Long = 0,
    val connected: Boolean = false,
    val remembered: Boolean = false,
    val verified: Boolean = false,
    val restoring: Boolean = false,
    val notice: String? = null,
    val workspace: Long = 0,
    val preview: PreviewTarget? = null,
)

internal class CredentialError(message: String) : IllegalStateException(message)

// Keep credential material out of the observable state and its generated toString().
internal class ActiveKey(val value: String, val serial: Long) {
    val previewOwner = PreviewOwner()
}

internal class StudioSession(private val storage: CredentialStore) {
    private val changes = Mutex()
    private val state = MutableStateFlow(Connection(restoring = true))
    val connection = state.asStateFlow()
    @Volatile private var current: ActiveKey? = null

    suspend fun restore() = changes.withLock {
        if (!state.value.restoring) return@withLock
        try {
            val key = withContext(Dispatchers.IO) { storage.load() }
            replace(key, remembered = key != null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            replace(null, remembered = true, notice = "Couldn’t read the saved key. Remove it or enter a new key.")
        }
    }

    suspend fun connect(
        candidate: String,
        remember: Boolean,
        validate: suspend (String) -> Unit,
        onCommit: () -> Unit,
    ) {
        val serial = state.value.serial
        validate(candidate)
        changes.withLock {
            currentCoroutineContext().ensureActive()
            if (serial != state.value.serial) throw CredentialError("The account changed. Try again.")
            onCommit()
            // Once storage starts changing, finish both the write and publication even
            // if Android destroys the credential activity or the user switches panels.
            withContext(NonCancellable) {
                try {
                    withContext(Dispatchers.IO) {
                        if (remember) storage.save(candidate) else storage.clear()
                    }
                } catch (_: Exception) {
                    val message = "Couldn’t update the saved key. Remove it in Account and try again."
                    replace(null, remembered = true, notice = message)
                    throw CredentialError(message)
                }
                replace(candidate, remembered = remember, verified = true)
            }
        }
    }

    suspend fun disconnect(serial: Long) = withContext(NonCancellable) {
        changes.withLock {
            if (serial != state.value.serial) return@withLock
            replace(null, remembered = false)
            try {
                withContext(Dispatchers.IO) { storage.clear() }
            } catch (_: Exception) {
                state.update {
                    it.copy(remembered = true, notice = "Signed out, but the saved key may remain. Retry removal.")
                }
            }
        }
    }

    // All changes of account run under changes. Never reuse a private preview, even
    // when the replacement key has the same value or a window is being recreated.
    private fun replace(key: String?, remembered: Boolean, verified: Boolean = false, notice: String? = null) {
        val serial = state.value.serial + 1
        current = key?.let { ActiveKey(it, serial) }
        state.update { previous ->
            Connection(
                serial, key != null, remembered, verified, notice = notice,
                workspace = if (previous.connected) serial else previous.workspace,
                preview = previous.preview?.takeIf { it.owner == null },
            )
        }
    }

    fun selectPreview(target: PreviewTarget) {
        state.update {
            if (target.owner != null && (!it.connected || target.owner !== current?.previewOwner)) {
                throw CancellationException("The preview session ended.")
            }
            it.copy(preview = target)
        }
    }

    fun active() = current ?: error("Connect your AI3D API key to continue.")
    fun ensureCurrent(key: ActiveKey) {
        if (key !== current) throw CancellationException("The account changed.")
    }

    suspend fun <T> authenticated(checkAccount: Boolean = false, perform: suspend (ActiveKey) -> T): T {
        val key = active()
        val result = try {
            perform(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.status == 401) {
                changes.withLock {
                    if (current === key) {
                        replace(null, state.value.remembered, notice = "AI3D rejected the key. Connect again.")
                    }
                }
            } else if (checkAccount) {
                state.update { if (it.serial == key.serial) it.copy(verified = false) else it }
            }
            throw e
        }
        ensureCurrent(key)
        if (checkAccount) state.update { if (it.serial == key.serial) it.copy(verified = true) else it }
        return result
    }
}
