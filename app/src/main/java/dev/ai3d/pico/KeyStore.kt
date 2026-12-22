package dev.ai3d.pico

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore as AndroidKeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores an opt-in credential in private, backup-excluded storage. Call from an IO dispatcher. */
internal class KeyStore(context: Context) : CredentialStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, "ai3d-credential"))

    override fun load(): String? = synchronized(lock) {
        val data = try {
            file.openRead().use { input -> input.readNBytes(MAX_RECORD_SIZE + 1) }
        } catch (e: FileNotFoundException) {
            if (recordExists()) throw e
            return@synchronized null
        }
        if (data.size !in (HEADER_SIZE + TAG_SIZE + 1)..MAX_RECORD_SIZE || data[0] != VERSION) {
            throw IOException("The saved AI3D key is unreadable.")
        }
        val store = openStore()
        val key = store.getKey(ALIAS, null) as? SecretKey
            ?: throw GeneralSecurityException("The saved AI3D key is unavailable.")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_SIZE * 8, data, 1, IV_SIZE))
        val plain = cipher.doFinal(data, HEADER_SIZE, data.size - HEADER_SIZE)
        try {
            plain.toString(Charsets.UTF_8).also {
                if (!KEY_FORMAT.matches(it)) throw IOException("The saved AI3D key is invalid.")
            }
        } finally {
            plain.fill(0)
        }
    }

    override fun save(key: String) = synchronized(lock) {
        require(KEY_FORMAT.matches(key)) { "Enter a valid AI3D API key." }
        val store = openStore()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(store))
        val iv = cipher.iv
        check(iv.size == IV_SIZE) { "The device could not protect the AI3D key." }
        val plain = key.toByteArray(Charsets.UTF_8)
        val encrypted = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
        val output = file.startWrite()
        try {
            output.write(VERSION.toInt())
            output.write(iv)
            output.write(encrypted)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        // AtomicFile can log a failed rename without throwing.
        if (load() != key) throw IOException("Could not verify the saved key.")
    }

    private fun recordExists(): Boolean {
        val base = file.baseFile
        return base.exists() || File(base.path + ".bak").exists() || File(base.path + ".new").exists()
    }

    override fun clear() = synchronized(lock) {
        file.delete()
        val store = openStore()
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS)
        if (recordExists() || store.containsAlias(ALIAS)) throw IOException("Could not remove the saved key.")
    }

    private fun openStore() = AndroidKeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun encryptionKey(store: AndroidKeyStore): SecretKey {
        val currentKey = store.getKey(ALIAS, null) as? SecretKey
        if (currentKey != null) return currentKey
        val specification = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(specification)
            generateKey()
        }
    }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "dev.ai3d.pico.customer-api-key.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val VERSION: Byte = 1
        private const val IV_SIZE = 12
        private const val TAG_SIZE = 16
        private const val HEADER_SIZE = 1 + IV_SIZE
        private const val MAX_RECORD_SIZE = HEADER_SIZE + 1024 + TAG_SIZE
        private val KEY_FORMAT = Regex("[!-~]{1,1024}")
        private val lock = Any()
    }
}
