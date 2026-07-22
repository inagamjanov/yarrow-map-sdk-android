//
//  Transport.kt
//  YarrowMapSDK
//
//  Internal networking core. A single `send` primitive that:
//
//   • injects the project `api_key` as a query parameter (never a bearer header),
//   • selects the gateway or legacy GIS host per request,
//   • applies the fallback policy — on a 5xx or a decode failure it retries the request's attached
//     legacy GIS variant (some gateway endpoints currently return 500 and rely on this),
//   • decodes tolerantly across three response envelope shapes: raw, {success,message,data}, and a
//     nested key path such as `search.data` or `data.path`.
//
//  suspend/throws is the primitive; managers wrap it for their callback-handler overloads.
//

package uz.yarrow.map_sdk.core

import android.util.Log
import com.google.gson.Gson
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

// MARK: - HTTP method
internal enum class HttpMethod { GET, POST, PUT, DELETE, PATCH }

// MARK: - Host selection
internal enum class TransportHost { GATEWAY, GIS }

// MARK: - Response unwrapping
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

// MARK: - API request
/** A fully resolved request description. `fallback` is a 0-or-1 element list to keep it flat. */
internal data class ApiRequest(
    val host: TransportHost,
    val path: String,
    val method: HttpMethod = HttpMethod.GET,
    val query: Map<String, String?> = emptyMap(),
    val bodyData: ByteArray? = null,
    val includeApiKey: Boolean = true,
    /** User access token sent as `Authorization: Bearer …` for user-authorized endpoints. */
    val bearerToken: String? = null,
    val unwrap: Unwrap = Unwrap.Raw,
    /** The legacy GIS variant to retry when this (gateway) request fails under AUTOMATIC. */
    val fallback: List<ApiRequest> = emptyList(),
) {
    companion object {
        /** Serializes any object (maps / lists / primitives) to a JSON body. */
        fun jsonBody(obj: Any?): ByteArray = GSON.toJson(obj).toByteArray(Charsets.UTF_8)
    }

    // Data class with a ByteArray field: identity-based equals/hashCode are fine here (requests are
    // never compared), but override to silence the array-in-data-class warning.
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

private val GSON = Gson()

// MARK: - Transport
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
        request.bearerToken?.takeIf { it.isNotEmpty() }?.let {
            builder.header("Authorization", "Bearer $it")
        }
        val emptyBody = ByteArray(0).toRequestBody(mediaType)
        val body = request.bodyData?.toRequestBody(mediaType)
        when (request.method) {
            HttpMethod.GET -> builder.get()
            HttpMethod.POST -> builder.post(body ?: emptyBody)
            HttpMethod.PUT -> builder.put(body ?: emptyBody)
            HttpMethod.PATCH -> builder.patch(body ?: emptyBody)
            HttpMethod.DELETE -> if (body != null) builder.delete(body) else builder.delete()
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
                    // success, not a decode failure — treat it as a JSON null.
                    return@withContext decodeTolerant<T>(bodyString.ifBlank { "null" }, request.unwrap, type)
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

    // MARK: - Helpers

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

    // MARK: - Tolerant decoding

    /**
     * Decodes `T` trying, in order: the nested key path (when given), the {success,message,data}
     * envelope, then the raw body. The first strategy that yields a value wins; otherwise the last
     * error is thrown so the caller can fall back.
     */
    private fun <T> decodeTolerant(body: String, unwrap: Unwrap, type: Type): T {
        val root: JsonElement = JsonParser.parseString(body)
        var lastError: Exception? = null

        // 1) Explicit nested key path (e.g. ["search","data"], ["data","path"]).
        if (unwrap is Unwrap.KeyPath && unwrap.keys.isNotEmpty()) {
            try {
                return GSON.fromJson(dig(root, unwrap.keys), type)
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

    /** Descends `keys` in a JSON object and returns the subtree so it can be decoded as `T`. */
    private fun dig(root: JsonElement, keys: List<String>): JsonElement {
        var current = root
        for (key in keys) {
            val obj = current as? JsonObject ?: (current.takeIf { it.isJsonObject }?.asJsonObject)
                ?: throw YarrowError.Decoding("missing key '$key'")
            current = obj.get(key) ?: throw YarrowError.Decoding("missing key '$key'")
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
