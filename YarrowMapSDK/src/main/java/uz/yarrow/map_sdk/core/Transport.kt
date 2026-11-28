// Networking core. A single suspend `send` primitive: injects the project api_key as a query
// parameter (never a bearer header), attaches a signed-in user's token as both
// `Authorization: Bearer` and the `access_token` cookie for user-authorized endpoints, picks the
// gateway or legacy GIS host, and on a 5xx or decode failure retries the attached legacy GIS
// variant (some gateway endpoints still 500 and rely on this). Managers wrap it for their
// callback overloads.

package uz.yarrow.map_sdk.core

import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.lang.reflect.Type
import java.util.concurrent.TimeUnit

// --- HTTP method ---
internal enum class HttpMethod { GET, POST, PUT, DELETE, PATCH }

// --- Host selection ---
internal enum class TransportHost { GATEWAY, GIS }

// --- Response unwrapping ---
/**
 * Strategy for extracting `T` from a 2xx body. The decoder also tries the envelope and raw
 * strategies as fallbacks, so this is a hint for the nested case, not a hard contract.
 */
internal sealed class Unwrap {
    /** Decode T from the whole body. */
    object Raw : Unwrap()

    /** `{ success, message, data: T }`. */
    object Envelope : Unwrap()

    /** Navigate to nested keys, then decode T (e.g. `["search", "data"]`). */
    data class KeyPath(val keys: List<String>) : Unwrap()
}

// --- API request ---
/** A fully resolved request description. `fallback` is a 0-or-1 element list to keep it flat. */
internal data class ApiRequest(
    val host: TransportHost,
    val path: String,
    val method: HttpMethod = HttpMethod.GET,
    val query: Map<String, String?> = emptyMap(),
    val bodyData: ByteArray? = null,
    val includeApiKey: Boolean = true,
    /**
     * The signed-in user's access token, for endpoints that act on behalf of a user (map-editor,
     * map-service, user). Sent both as `Authorization: Bearer ...` and as the `access_token`
     * cookie, see [authorizationHeaders]. `null` for key-only endpoints.
     */
    val bearerToken: String? = null,
    val unwrap: Unwrap = Unwrap.Raw,
    /** The legacy GIS variant to retry when this (gateway) request fails under AUTOMATIC. */
    val fallback: List<ApiRequest> = emptyList(),
) {
    companion object {
        /** Serializes any object (maps / lists / primitives) to a JSON body. */
        fun jsonBody(obj: Any?): ByteArray = GSON.toJson(obj).toByteArray(Charsets.UTF_8)

        /**
         * Serializes maps / lists / primitives with sorted object keys and without HTML escaping,
         * so the wire bytes are deterministic (stable logs, byte-exact tests). A Kotlin `null` map
         * value is omitted, like Swift's `encodeIfPresent` for an absent optional field; pass
         * `JsonNull.INSTANCE` for an explicit JSON `null` (Swift's `JSONValue.null`).
         *
         * A NaN or infinite number cannot be represented in JSON: it throws
         * [YarrowError.Unsupported] naming the field, so nothing is sent.
         */
        fun sortedJsonBody(obj: Any?): ByteArray =
            SORTED_GSON.toJson(normalizedForJson(obj, path = "")).toByteArray(Charsets.UTF_8)

        private fun normalizedForJson(value: Any?, path: String): Any? = when (value) {
            null -> null
            is Map<*, *> -> java.util.TreeMap<String, Any?>().also { sorted ->
                for ((key, item) in value) {
                    if (item == null) continue
                    val name = key.toString()
                    sorted[name] = normalizedForJson(item, if (path.isEmpty()) name else "$path.$name")
                }
            }
            is Iterable<*> -> value.mapIndexed { index, item -> normalizedForJson(item, "$path[$index]") }
            is Array<*> -> value.mapIndexed { index, item -> normalizedForJson(item, "$path[$index]") }
            is Double -> value.also { checkFinite(it.isNaN() || it.isInfinite(), path, it) }
            is Float -> value.also { checkFinite(it.isNaN() || it.isInfinite(), path, it) }
            else -> value
        }

        private fun checkFinite(invalid: Boolean, path: String, value: Any) {
            if (!invalid) return
            val field = path.ifEmpty { "a value" }
            throw YarrowError.Unsupported("The request cannot be sent: $field = $value is not valid JSON.")
        }
    }

    // Requests are never compared; identity equals/hashCode just silence the
    // ByteArray-in-data-class warning.
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

private val GSON = Gson()
// serializeNulls so an explicit JsonNull is written; absent (Kotlin null) fields are already
// dropped by normalizedForJson before serialization.
private val SORTED_GSON: Gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()

// --- User authorization ---

/**
 * The headers that carry a signed-in user's access token.
 *
 * The gateway's OpenAPI spec declares every user-authorized operation (map-editor, map-service,
 * user) with BOTH an `HTTPBearer` scheme and an optional `access_token` cookie, and the gateway
 * reads either one, so the token is sent both ways. A caller that passes the full header value
 * ("Bearer eyJ...") is tolerated. A token with characters outside RFC 6265's cookie-octet set
 * (space, quote, comma, semicolon, backslash, controls) would corrupt the Cookie header, so it
 * travels in the bearer header alone. A blank token sends nothing. OkHttp keeps no cookie jar
 * here, so a stored cookie can never stand in for the token supplied.
 */
internal fun authorizationHeaders(userToken: String): Map<String, String> {
    var token = userToken.trim()
    if (token.lowercase().startsWith("bearer ")) token = token.substring("bearer ".length).trim()
    if (token.isEmpty()) return emptyMap()
    val headers = linkedMapOf("Authorization" to "Bearer $token")
    if (token.all { isCookieOctet(it) }) headers["Cookie"] = "access_token=$token"
    return headers
}

/** RFC 6265 `cookie-octet`: visible US-ASCII except `"`, `,`, `;` and `\`. */
private fun isCookieOctet(c: Char): Boolean = when (c.code) {
    0x21, in 0x23..0x2B, in 0x2D..0x3A, in 0x3C..0x5B, in 0x5D..0x7E -> true
    else -> false
}

// --- Transport ---
internal class Transport {

    private val logTag = "YarrowSDK-Transport"

    /** The async primitive: builds, sends, applies fallback, and decodes tolerantly. */
    suspend fun <T> send(request: ApiRequest, type: Type): T = withContext(Dispatchers.IO) {
        val config = YarrowMaps.configurationOrNull ?: throw YarrowError.NotConfigured

        // GIS_ONLY forces the legacy variant up front (when one exists).
        if (config.fallback == YarrowMaps.FallbackPolicy.GIS_ONLY &&
            request.host == TransportHost.GATEWAY && request.fallback.isNotEmpty()
        ) {
            return@withContext send<T>(request.fallback.first(), type)
        }

        val url = buildUrl(request, config)
        val tag = "$logTag | ${request.method} | ${request.path}"

        val mediaType = "application/json".toMediaType()
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("Accept-Language", config.language)
        request.bearerToken?.let { token ->
            authorizationHeaders(token).forEach { (name, value) -> builder.header(name, value) }
        }
        val emptyBody = ByteArray(0).toRequestBody(mediaType)
        val body = request.bodyData?.toRequestBody(mediaType)
        when (request.method) {
            HttpMethod.GET -> builder.get()
            HttpMethod.POST -> builder.post(body ?: emptyBody)
            HttpMethod.PUT -> builder.put(body ?: emptyBody)
            HttpMethod.PATCH -> builder.patch(body ?: emptyBody)
            // Like the iOS transport, only POST / PUT / PATCH carry a body.
            HttpMethod.DELETE -> builder.delete()
        }

        try {
            client.newCall(builder.build()).execute().use { response ->
                val status = response.code
                val bodyString = response.body?.string().orEmpty()

                if (status !in 200..299) {
                    Log.e(tag, "HTTP $status")
                    fallbackTarget(request, config)?.let {
                        Log.i(tag, "falling back to GIS host")
                        return@withContext send<T>(it, type)
                    }
                    throw YarrowError.Http(status, parseErrorMessage(bodyString))
                }

                try {
                    // A blank 2xx body (some mutating endpoints answer 200 with no content) is a
                    // success, not a decode failure; decode it as JSON null.
                    return@withContext decodeTolerant<T>(bodyString.ifBlank { "null" }, request.unwrap, type)
                } catch (e: YarrowError.Http) {
                    // The envelope said success:false. That is the server's definitive answer,
                    // not a decode problem, so surface it as-is instead of retrying the legacy
                    // host or rewrapping it as Decoding.
                    Log.e(tag, "server reported failure: ${e.serverMessage}")
                    throw e
                } catch (e: Exception) {
                    Log.e(tag, "decode failed: ${e.message}")
                    fallbackTarget(request, config)?.let {
                        Log.i(tag, "falling back to GIS host after decode failure")
                        return@withContext send<T>(it, type)
                    }
                    throw YarrowError.Decoding(e.message ?: "decode failed")
                }
            }
        } catch (e: YarrowError) {
            throw e
        } catch (e: IOException) {
            Log.e(tag, e.message ?: "network error")
            fallbackTarget(request, config)?.let { return@withContext send<T>(it, type) }
            throw YarrowError.Network(e.message ?: "network error")
        }
    }

    // --- Helpers ---

    /** The legacy variant to retry, or `null` when fallback is disabled or none is attached. */
    private fun fallbackTarget(request: ApiRequest, config: YarrowMaps.Configuration): ApiRequest? {
        if (config.fallback != YarrowMaps.FallbackPolicy.AUTOMATIC) return null
        return request.fallback.firstOrNull()
    }

    private fun buildUrl(request: ApiRequest, config: YarrowMaps.Configuration): okhttp3.HttpUrl {
        val base = if (request.host == TransportHost.GATEWAY) config.hosts.gateway else config.hosts.gis
        val normalizedBase = if (base.endsWith("/")) base else "$base/"
        val httpUrl = (normalizedBase + request.path).toHttpUrlOrNull() ?: throw YarrowError.InvalidURL
        val urlBuilder = httpUrl.newBuilder()
        // Sorted for deterministic URLs (aids caching / debugging), mirroring the iOS transport.
        request.query.toSortedMap().forEach { (name, value) ->
            if (value != null) urlBuilder.addQueryParameter(name, value)
        }
        if (request.includeApiKey) urlBuilder.addQueryParameter("api_key", config.accessToken)
        return urlBuilder.build()
    }

    // --- Tolerant decoding ---

    /**
     * Decodes `T` trying, in order: the nested key path (when given), the {success,message,data}
     * envelope, then the raw body. The first strategy that yields a value wins; otherwise the last
     * error propagates (and may trigger the GIS fallback in `send`).
     */
    private fun <T> decodeTolerant(body: String, unwrap: Unwrap, type: Type): T {
        val root: JsonElement = JsonParser.parseString(body)
        var lastError: Exception? = null

        // 1) Explicit nested key path (e.g. ["search","data"], ["data","path"]).
        if (unwrap is Unwrap.KeyPath && unwrap.keys.isNotEmpty()) {
            try {
                return GSON.fromJson(dig(root, unwrap.keys), type)
            } catch (e: YarrowError.Http) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }

        // 2) App envelope: { success, message, data: T }. A success:false is a real error
        //    regardless of whether `data` is present (matches iOS Envelope<T> semantics).
        if (root.isJsonObject) {
            val obj = root.asJsonObject
            val success = obj.get("success")
            if (success != null && success.isJsonPrimitive && success.asJsonPrimitive.isBoolean &&
                !success.asBoolean
            ) {
                val message = obj.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                throw YarrowError.Http(200, message)
            }
            if (obj.has("data")) {
                val dataEl = obj.get("data")
                if (dataEl != null && !dataEl.isJsonNull) {
                    try {
                        return GSON.fromJson(dataEl, type)
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
            }
        }

        // 3) Raw body decoded directly as T.
        return try {
            GSON.fromJson(root, type)
        } catch (e: Exception) {
            throw lastError ?: e
        }
    }

    /**
     * Descends `keys` in a JSON object and returns that subtree.
     *
     * Throws [YarrowError.Http] (status 200) when an object on the path reports `success:false`
     * (e.g. `{"search":{"success":false,"message":"...","data":null}}`), and
     * [YarrowError.Decoding] when a key is missing or the subtree is `null` or a bare primitive.
     */
    private fun dig(root: JsonElement, keys: List<String>): JsonElement {
        var current = root
        keys.forEachIndexed { depth, key ->
            if (!current.isJsonObject) {
                val path = keys.take(depth).joinToString(".")
                throw YarrowError.Decoding("'$path' is not an object")
            }
            val obj = current.asJsonObject
            val success = obj.get("success")
            if (success != null && success.isJsonPrimitive && success.asJsonPrimitive.isBoolean &&
                !success.asBoolean
            ) {
                val message = obj.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                throw YarrowError.Http(200, message)
            }
            current = obj.get(key) ?: throw YarrowError.Decoding("missing key '$key'")
        }
        if (!current.isJsonObject && !current.isJsonArray) {
            val kind = if (current.isJsonNull) "null" else "not an object or array"
            throw YarrowError.Decoding("'${keys.joinToString(".")}' is $kind")
        }
        return current
    }

    /** FastAPI-style error extraction: `{detail}` (string or `[{msg}]`) or `{message}`. */
    private fun parseErrorMessage(body: String): String? {
        val root = try {
            JsonParser.parseString(body)
        } catch (e: Exception) {
            return null
        }
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject
        obj.get("detail")?.let { detail ->
            if (detail.isJsonPrimitive) return detail.asString
            if (detail.isJsonArray && detail.asJsonArray.size() > 0) {
                val first = detail.asJsonArray[0]
                if (first.isJsonObject) first.asJsonObject.get("msg")?.takeIf { it.isJsonPrimitive }?.let {
                    return it.asString
                }
            }
        }
        obj.get("message")?.takeIf { it.isJsonPrimitive }?.let { return it.asString }
        return null
    }

    companion object {
        private val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

/** Reified convenience: infers the decode type from the call site. */
internal suspend inline fun <reified T> Transport.send(request: ApiRequest): T =
    send(request, object : TypeToken<T>() {}.type)
