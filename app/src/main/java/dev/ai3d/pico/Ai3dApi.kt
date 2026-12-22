package dev.ai3d.pico

import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(
    val status: Int,
    message: String,
    val possiblySubmitted: Boolean = false,
    val retryAfterSeconds: Long? = null,
) : IOException(message)

class Ai3dApi {
    suspend fun models(): JSONArray = json("GET", "/v2/models").getJSONArray("models")

    suspend fun prices(): JSONArray = json("GET", "/v2/billing/prices").getJSONArray("prices")

    suspend fun openApi(): JSONObject = json("GET", "/v2/openapi.json")

    suspend fun modelGuide(id: String): String {
        require(MODEL_ID.matches(id)) { "Invalid AI3D model ID." }
        return execute(httpRequest("GET", "/v2/models/$id/llm.txt", null), false) { response ->
            readText(response, MAX_JSON_BYTES)
        }
    }

    // /auth/status reports whether account auth is enabled. /account validates the supplied key.
    suspend fun account(key: String): JSONObject = json("GET", "/v2/account", key)

    suspend fun creations(key: String, cursor: String? = null): JSONObject {
        val url = "$ORIGIN/v2/account/creations".toHttpUrl().newBuilder()
            .addQueryParameter("limit", "25")
        if (cursor != null) url.addQueryParameter("cursor", cursor)
        return json("GET", url.build().toString(), key)
    }

    suspend fun job(key: String, id: String): JSONObject {
        require(JOB_ID.matches(id)) { "Enter a valid AI3D job ID." }
        return json("GET", "/v2/jobs/$id", key)
    }

    suspend fun recover(key: String, idempotencyKey: String): JSONObject {
        require(IDEMPOTENCY_KEY.matches(idempotencyKey)) { "Invalid request ID." }
        return json("GET", "/v2/jobs/recovery/$idempotencyKey", key)
    }

    suspend fun recover(key: String, idempotencyKey: String, request: JSONObject): JSONObject =
        json("POST", "/v2/jobs/recover", key, request, idempotencyKey)

    suspend fun quote(
        key: String,
        request: JSONObject,
        route: String = "/v2/jobs",
        idempotencyKey: String? = null,
    ): JSONObject {
        require(route in QUOTED_ROUTES) { "AI3D does not offer a quote for this operation." }
        return json("POST", "$route/quote", key, request, idempotencyKey)
    }

    suspend fun submit(
        key: String,
        request: JSONObject,
        idempotencyKey: String,
        route: String = "/v2/jobs",
        quoteToken: String? = null,
    ): JSONObject {
        require(route in JOB_ROUTES) { "This AI3D job route is unavailable." }
        return json("POST", route, key, request, idempotencyKey, quoteToken, mayCreateJob = true)
    }

    /**
     * Runs a documented customer operation against AI3D. Account security and provider
     * administration stay in the account portal. Use submit() for generation jobs.
     */
    suspend fun request(
        key: String?,
        method: String,
        path: String,
        body: JSONObject? = null,
        idempotencyKey: String? = null,
    ): JSONObject {
        val verb = method.uppercase(Locale.ROOT)
        val endpoint = apiUrl(path).encodedPath
        require(
            (verb == "GET" && (endpoint in CUSTOMER_GET || CUSTOMER_GET_PATH.matches(endpoint))) ||
                (verb == "POST" && (endpoint in CUSTOMER_POST || CUSTOMER_POST_PATH.matches(endpoint))) ||
                (verb == "PATCH" && CUSTOMER_PATCH_PATH.matches(endpoint)) ||
                (verb == "DELETE" && CUSTOMER_DELETE_PATH.matches(endpoint)),
        ) { "This AI3D operation is unavailable in the workspace." }
        return json(verb, path, key, body, idempotencyKey)
    }

    /** Consumes and closes stream. Confirm the user's selected media before calling this method. */
    suspend fun upload(key: String, stream: InputStream, mime: String, filename: String): String =
        stream.use { input ->
            val type = mime.lowercase(Locale.ROOT)
            val extension = UPLOAD_TYPES[type]
                ?: throw ApiException(415, "Choose a PNG, JPEG, WebP, MP4, MOV, or WebM file.")
            val isVideo = type.startsWith("video/")
            val field = if (isVideo) "video" else "image"
            val maxMib = if (isVideo) 30 else 10
            val safeFilename = filename.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_").take(100).trim('.')
                .ifEmpty { "input.$extension" }
            val media = object : RequestBody() {
                override fun contentType() = type.toMediaType()
                override fun isOneShot() = true

                override fun writeTo(sink: BufferedSink) {
                    val buffer = ByteArray(16 * 1024)
                    var sent = 0L
                    while (true) {
                        val length = input.read(buffer)
                        if (length < 0) break
                        sent += length
                        if (sent > maxMib * MIB) {
                            throw ApiException(413, "Choose an $field smaller than $maxMib MiB.")
                        }
                        sink.write(buffer, 0, length)
                    }
                    if (sent == 0L) throw ApiException(400, "The selected file is empty.")
                }
            }
            val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart(field, safeFilename, media)
                .build()
            val request = httpRequest("POST", "/v2/uploads", key, form)
            execute(request, false) { response ->
                val result = parseJson(response, false).optString("${field}_url")
                val signedUrl = result.toHttpUrlOrApiError()
                if (!signedUrl.encodedPath.startsWith("/v2/inputs/") || signedUrl.query == null) {
                    throw ApiException(response.code, "AI3D returned an unexpected upload URL.")
                }
                result
            }
        }

    suspend fun download(
        key: String,
        url: String,
        file: File,
        maxBytes: Long = 512 * MIB,
    ): File {
        require(maxBytes > 0) { "Set a positive download limit." }
        val resolved = apiUrl(url)
        require(DOWNLOAD_PATH.matches(resolved.encodedPath)) { "This AI3D download URL is unavailable." }
        val request = httpRequest("GET", resolved.toString(), key, accept = "*/*")
        return execute(request, false) { response ->
            val body = response.body ?: throw ApiException(response.code, "AI3D returned an empty file.")
            if (body.contentLength() > maxBytes) throw tooLarge()
            val directory = file.absoluteFile.parentFile
                ?: throw ApiException(0, "The download location is unavailable.")
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw ApiException(0, "The download location is unavailable.")
            }
            val temporary = File.createTempFile(".ai3d-", ".part", directory)
            try {
                val buffer = ByteArray(32 * 1024)
                var received = 0L
                body.byteStream().use { input ->
                    temporary.outputStream().buffered().use { output ->
                        while (true) {
                            val length = input.read(buffer)
                            if (length < 0) break
                            received += length
                            if (received > maxBytes) throw tooLarge()
                            output.write(buffer, 0, length)
                        }
                    }
                }
                if (received == 0L) throw ApiException(response.code, "AI3D returned an empty file.")
                if (!temporary.renameTo(file)) throw ApiException(0, "Could not save the AI3D file.")
                file
            } finally {
                temporary.delete()
            }
        }
    }

    private suspend fun json(
        method: String,
        path: String,
        key: String? = null,
        body: JSONObject? = null,
        idempotencyKey: String? = null,
        quoteToken: String? = null,
        mayCreateJob: Boolean = false,
    ): JSONObject {
        val jsonBody = when (method) {
            "POST", "PATCH" -> (body ?: JSONObject()).toString().toRequestBody(JSON_TYPE)
            else -> {
                require(body == null) { "This request does not accept a body." }
                null
            }
        }
        val request = httpRequest(method, path, key, jsonBody, idempotencyKey, quoteToken)
        return execute(request, mayCreateJob) { response -> parseJson(response, mayCreateJob) }
    }

    private fun httpRequest(
        method: String,
        path: String,
        key: String?,
        body: RequestBody? = null,
        idempotencyKey: String? = null,
        quoteToken: String? = null,
        accept: String = "application/json",
    ): Request {
        val builder = Request.Builder().url(apiUrl(path)).method(method, body)
            .header("Accept", accept)
            .header("Cache-Control", "no-store")
        if (key != null) {
            require(HEADER_VALUE.matches(key)) { "Enter a valid AI3D API key." }
            builder.header("Authorization", "Bearer $key")
        }
        if (idempotencyKey != null) {
            require(IDEMPOTENCY_KEY.matches(idempotencyKey)) { "Invalid request ID." }
            builder.header("Idempotency-Key", idempotencyKey)
        }
        if (quoteToken != null) {
            require(HEADER_VALUE.matches(quoteToken)) { "The AI3D quote is invalid." }
            builder.header("X-AI3D-Quote", quoteToken)
        }
        return builder.build()
    }

    private suspend fun <T> execute(
        request: Request,
        mayCreateJob: Boolean,
        read: (Response) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val call = CLIENT.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled() && e !is ApiException) logTransportFailure(e)
                val failure = e as? ApiException ?: transportError(mayCreateJob)
                continuation.resumeWithException(failure)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (!response.isSuccessful) throw responseError(response, mayCreateJob)
                        read(response)
                    }
                    continuation.resume(result)
                } catch (e: ApiException) {
                    continuation.resumeWithException(e)
                } catch (e: IOException) {
                    if (!call.isCanceled()) logTransportFailure(e)
                    continuation.resumeWithException(transportError(mayCreateJob))
                } catch (_: JSONException) {
                    continuation.resumeWithException(
                        ApiException(response.code, "AI3D returned an unexpected response.", mayCreateJob),
                    )
                }
            }
        })
    }

    private fun logTransportFailure(error: IOException) {
        Log.w("AI3D", "AI3D transport error (${error.javaClass.simpleName}).")
    }

    private fun parseJson(response: Response, mayCreateJob: Boolean): JSONObject {
        val text = readText(response, MAX_JSON_BYTES, mayCreateJob)
        return if (response.code == 204 && text.isEmpty()) JSONObject() else JSONObject(text)
    }

    private fun readText(response: Response, maxBytes: Long, mayCreateJob: Boolean = false): String {
        val source = response.body?.source() ?: return ""
        if (source.request(maxBytes + 1)) {
            throw ApiException(response.code, "AI3D returned an unexpectedly large response.", mayCreateJob)
        }
        return source.readUtf8()
    }

    private fun responseError(response: Response, mayCreateJob: Boolean): ApiException {
        val code = response.code
        val possiblySubmitted = mayCreateJob && (code == 408 || code >= 500)
        val message = when {
            code == 401 -> "AI3D could not authenticate this key."
            code == 402 -> "AI3D reports insufficient prepaid credits."
            code == 403 -> "This AI3D key does not have access to the operation."
            code == 404 -> "AI3D could not find that item."
            code == 408 || code >= 500 -> "AI3D did not complete the request (HTTP $code)."
            code == 413 -> "This file is too large for AI3D."
            code == 429 -> "AI3D is rate-limiting requests. Wait briefly and try again."
            code in 300..399 -> "AI3D redirected the request (HTTP $code)."
            else -> {
                val detail = apiErrorDetail(response)
                if (detail.isBlank()) "AI3D rejected the request (HTTP $code)." else detail
            }
        }
        return ApiException(
            code, message, possiblySubmitted, response.header("Retry-After")?.toLongOrNull(),
        )
    }

    private fun apiErrorDetail(response: Response): String {
        val result = try {
            JSONObject(response.peekBody(8192).string())
        } catch (_: JSONException) {
            return ""
        }
        val detail = result.opt("detail") ?: result.opt("error")
        var message = when (detail) {
            is String -> detail
            is JSONObject -> detail.optString("message").ifEmpty { detail.optString("code") }
            is JSONArray -> buildList {
                for (index in 0 until minOf(detail.length(), 3)) {
                    val issue = detail.optJSONObject(index) ?: continue
                    val location = issue.optJSONArray("loc") ?: JSONArray()
                    val field = location.optString(location.length() - 1)
                    add("$field ${issue.optString("msg")}".trim())
                }
            }.joinToString(". ")
            else -> ""
        }
        for (secret in listOf(
            response.request.header("Authorization")?.removePrefix("Bearer "),
            response.request.header("X-AI3D-Quote"),
        )) {
            if (!secret.isNullOrEmpty()) message = message.replace(secret, "[redacted]")
        }
        return message.replace(URL_IN_ERROR, "[URL]").replace(CONTROL_CHARACTERS, " ").take(300)
    }

    private fun apiUrl(value: String): HttpUrl {
        val candidate = if (value.startsWith('/') && !value.startsWith("//")) "$ORIGIN$value" else value
        val uri = try {
            URI(candidate)
        } catch (_: java.net.URISyntaxException) {
            throw IllegalArgumentException("Invalid AI3D URL.")
        }
        require(
            uri.scheme == "https" && uri.rawAuthority.equals(HOST, ignoreCase = true) &&
                uri.fragment == null && uri.rawPath.startsWith("/v2/"),
        ) { "Use an HTTPS URL on the AI3D API." }
        require(uri.rawPath.split('/').all { segment ->
            val decoded = URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
            decoded != "." && decoded != ".." &&
                decoded.none { it == '/' || it == '\\' || it == '%' || it.isISOControl() }
        }) { "Invalid AI3D path." }
        return candidate.toHttpUrl()
    }

    private fun String.toHttpUrlOrApiError(): HttpUrl = try {
        apiUrl(this)
    } catch (_: IllegalArgumentException) {
        throw ApiException(0, "AI3D returned an unexpected upload URL.")
    }

    private fun transportError(mayCreateJob: Boolean) = ApiException(
        0,
        if (mayCreateJob) "AI3D did not confirm submission. Check the original request before trying again."
        else "Could not complete the AI3D request. Check your connection and try again.",
        mayCreateJob,
    )

    private fun tooLarge() = ApiException(413, "This artifact exceeds the download limit.")

    companion object {
        const val ORIGIN = "https://api.ai3d.dev"
        private const val HOST = "api.ai3d.dev"
        private const val MIB = 1024L * 1024
        private const val MAX_JSON_BYTES = 8 * MIB
        private const val UUID_PATH = "[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}"
        private val JOB_ID = Regex(UUID_PATH)
        private val MODEL_ID = Regex("[a-z0-9][a-z0-9-]{0,100}")
        private val IDEMPOTENCY_KEY = Regex("[A-Za-z0-9._:-]{1,128}")
        private val HEADER_VALUE = Regex("[!-~]{1,1024}")
        private val URL_IN_ERROR = Regex("https?://[^\\s\"]+", RegexOption.IGNORE_CASE)
        private val CONTROL_CHARACTERS = Regex("[\\p{Cntrl}]")
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val QUOTED_ROUTES = setOf(
            "/v2/jobs", "/v2/auto-rig", "/v2/anigen", "/v2/worldlabs", "/v2/image2worldviews",
        )
        private val JOB_ROUTES = QUOTED_ROUTES + setOf(
            "/v2/face-rig", "/v2/splat-face-rig", "/v2/face-studio/jobs",
        )
        private val CUSTOMER_GET = setOf(
            "/v2/account", "/v2/account/creations", "/v2/account/viewern-sets", "/v2/billing/plan",
            "/v2/billing/packages", "/v2/billing/prices", "/v2/models", "/v2/anigen/animations",
            "/v2/face-rig/capabilities", "/v2/splat-face-rig/capabilities", "/v2/jobs/search",
        )
        private val CUSTOMER_GET_PATH = Regex(
            "/v2/(jobs/$UUID_PATH(?:/input|/webhook)?|scenes/$UUID_PATH(?:/manifest)?|" +
                "viewer/$UUID_PATH|image2worldviews/$UUID_PATH/debug)",
        )
        private val CUSTOMER_POST = setOf(
            "/v2/rig-check", "/v2/scenes", "/v2/account/viewern-sets", "/v2/account/promotions/redeem",
        )
        private val CUSTOMER_POST_PATH = Regex("/v2/jobs/$UUID_PATH/(?:share|webhook/retry)")
        private val CUSTOMER_PATCH_PATH = Regex("/v2/jobs/$UUID_PATH/metadata")
        private val CUSTOMER_DELETE_PATH = Regex("/v2/account/viewern-sets/$UUID_PATH")
        private val DOWNLOAD_PATH = Regex(
            "/v2/(?:jobs/$UUID_PATH/(?:artifacts/[^/]+|input/image|inputs/[0-9]+)|" +
                "viewer/$UUID_PATH/(?:artifacts/[^/]+|input)|hosted/[^/]+/[^/]+/artifacts/[^/]+)",
        )
        private val UPLOAD_TYPES = mapOf(
            "image/png" to "png", "image/jpeg" to "jpg", "image/webp" to "webp",
            "video/mp4" to "mp4", "video/quicktime" to "mov", "video/webm" to "webm",
        )
        private val CLIENT = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
