package dev.ai3d.pico

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

class Ai3dApiTest {
    private val api = Ai3dApi()
    private val fakeKey = "dummy-test-key"

    @Test
    fun rejectsNoncanonicalOriginsBeforeSendingAKey() {
        val untrusted = listOf(
            "http://api.ai3d.dev/v2/account",
            "https://api.ai3d.dev.attacker.invalid/v2/account",
            "https://api.ai3d.dev@attacker.invalid/v2/account",
            "https://api.ai3d.dev:8443/v2/account",
            "//attacker.invalid/v2/account",
        )
        for (url in untrusted) {
            assertThrows(url, IllegalArgumentException::class.java) {
                runBlocking { api.request(fakeKey, "GET", url) }
            }
        }
    }

    @Test
    fun rejectsPrivilegedAndAmbiguousPathsInTools() {
        val disallowed = listOf(
            "/v2/admin/provider-keys",
            "/v2/jobs/../account",
            "/v2/jobs/%2e%2e/account",
            "/v2/jobs/%252e%252e/account",
            "/v2/jobs/%2faccount",
        )
        for (path in disallowed) {
            assertThrows(path, IllegalArgumentException::class.java) {
                runBlocking { api.request(fakeKey, "GET", path) }
            }
        }
    }

    @Test
    fun privateDownloaderRejectsUntrustedUrlAndNonartifactPath() {
        val disallowed = listOf(
            "https://files.attacker.invalid/v2/jobs/123/artifacts/object.glb",
            "https://api.ai3d.dev/v2/account",
        )
        for (url in disallowed) {
            assertThrows(url, IllegalArgumentException::class.java) {
                runBlocking { api.download(fakeKey, url, File("unused-test-target")) }
            }
        }
    }
}
