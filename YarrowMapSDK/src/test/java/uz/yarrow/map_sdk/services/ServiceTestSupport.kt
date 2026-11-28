// Test plumbing for the service tests: handler-style stubbing on top of testing/StubServer (the
// iOS suites answer through a URLProtocol handler), readers for what was sent, a main dispatcher
// for the callback overloads, and a small JSON-schema validator over the map-service subset of the
// backend's OpenAPI spec (fixture map-service_openapi_subset.json).

package uz.yarrow.map_sdk.services

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.fail
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.testing.Fixtures
import uz.yarrow.map_sdk.testing.StubServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A JSON reply. */
fun json(text: String, code: Int = 200): MockResponse = MockResponse().setResponseCode(code).setBody(text)

/** A fixture reply. */
fun fixture(name: String, code: Int = 200): MockResponse = json(Fixtures.text(name), code)

/** Answers every request through [handler] (instead of a queue), like the iOS stub protocols. */
fun StubServer.respond(handler: (RecordedRequest) -> MockResponse): StubServer = apply {
    server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = handler(request)
    }
}

/** Every request recorded so far, in order (consumes them). */
fun StubServer.requests(): List<RecordedRequest> {
    val out = mutableListOf<RecordedRequest>()
    while (true) out.add(server.takeRequest(200, TimeUnit.MILLISECONDS) ?: break)
    return out
}

/** The percent-encoded path, without the query (keeps a trailing slash). */
val RecordedRequest.encodedPath: String
    get() = requestUrl?.encodedPath ?: path.orEmpty().substringBefore('?')

/** The decoded query parameters. */
val RecordedRequest.query: Map<String, String>
    get() {
        val url = requestUrl ?: return emptyMap()
        return url.queryParameterNames.associateWith { url.queryParameter(it).orEmpty() }
    }

/** The body as text, or `null` when none was sent. */
val RecordedRequest.bodyText: String?
    get() = if (bodySize == 0L) null else body.clone().readUtf8()

/** The body parsed as a JSON object. */
val RecordedRequest.jsonBody: JsonObject
    get() = JsonParser.parseString(bodyText ?: error("no body")).asJsonObject

fun parse(text: String): JsonElement = JsonParser.parseString(text)

/** The [YarrowError] [block] throws; fails the test when it returns or throws anything else. */
suspend fun yarrowError(block: suspend () -> Unit): YarrowError {
    try {
        block()
    } catch (e: YarrowError) {
        return e
    } catch (e: Throwable) {
        fail("not a YarrowError: $e")
    }
    fail("expected a YarrowError")
    throw IllegalStateException()
}

/** The `YarrowError.Decoding` detail [block] throws; fails the test otherwise. */
fun decodingFailure(label: String, block: () -> Unit): String {
    try {
        block()
    } catch (e: YarrowError.Decoding) {
        return e.detail
    } catch (e: Throwable) {
        fail("$label: unexpected $e")
    }
    fail("$label decoded; expected YarrowError.Decoding")
    throw IllegalStateException()
}

/** Runs [body] with `Dispatchers.Main` replaced, so callback overloads deliver in a JVM test. */
@OptIn(ExperimentalCoroutinesApi::class)
fun <T> withMainDispatcher(body: () -> T): T {
    Dispatchers.setMain(Dispatchers.Unconfined)
    try {
        return body()
    } finally {
        Dispatchers.resetMain()
    }
}

/** Waits for a callback overload's single delivery. */
class Delivery<T> {
    private val latch = CountDownLatch(1)
    @Volatile private var value: T? = null

    fun deliver(result: T) {
        value = result
        latch.countDown()
    }

    fun await(seconds: Long = 5): T {
        if (!latch.await(seconds, TimeUnit.SECONDS)) fail("the callback was not delivered")
        @Suppress("UNCHECKED_CAST")
        return value as T
    }
}

// --- OpenAPI subset ---

/**
 * The map-service part of the backend's OpenAPI spec, with a small JSON-schema validator for
 * request bodies (the subset of JSON Schema the spec uses: `type`, `properties`, `required`,
 * `anyOf`, `$ref`, `enum`, `minimum`, `maximum`, `additionalProperties`).
 */
class MapServiceSpec private constructor(
    val operations: List<Operation>,
    private val schemas: JsonObject,
) {
    class Operation(
        val path: String,
        val method: String,
        val queryParameters: Set<String>,
        val requiredQueryParameters: Set<String>,
        val requestBodySchema: String?,
        val requiresBearer: Boolean,
    )

    fun operation(path: String, method: String): Operation? =
        operations.firstOrNull { it.path == path && it.method == method }

    fun enumValues(schemaName: String): Set<String> =
        schemas.getAsJsonObject(schemaName)?.getAsJsonArray("enum")?.map { it.asString }?.toSet() ?: emptySet()

    fun validate(value: JsonElement, schemaName: String): List<String> {
        val schema = schemas.getAsJsonObject(schemaName) ?: return listOf("unknown schema $schemaName")
        return validate(value, schema, schemaName)
    }

    private fun validate(value: JsonElement, schema: JsonObject, path: String): List<String> {
        schema.get("\$ref")?.asString?.let { ref ->
            val name = ref.substringAfterLast('/')
            val target = schemas.getAsJsonObject(name) ?: return listOf("$path: unresolved $ref")
            return validate(value, target, path)
        }
        schema.getAsJsonArray("anyOf")?.let { options ->
            val matches = options.any { validate(value, it.asJsonObject, path).isEmpty() }
            return if (matches) emptyList() else listOf("$path: $value matches no anyOf branch")
        }
        val errors = mutableListOf<String>()
        when (schema.get("type")?.asString) {
            "object" -> {
                if (!value.isJsonObject) return listOf("$path: not an object")
                val obj = value.asJsonObject
                val properties = schema.getAsJsonObject("properties") ?: JsonObject()
                val open = schema.get("additionalProperties")?.asBoolean == true || properties.size() == 0
                for ((key, member) in obj.entrySet()) {
                    val propertySchema = properties.getAsJsonObject(key)
                    if (propertySchema != null) errors += validate(member, propertySchema, "$path.$key")
                    else if (!open) errors += "$path: unknown key $key"
                }
                for (key in schema.getAsJsonArray("required")?.map { it.asString } ?: emptyList()) {
                    if (!obj.has(key)) errors += "$path: missing required $key"
                }
            }
            "string" -> {
                if (!(value.isJsonPrimitive && value.asJsonPrimitive.isString)) return listOf("$path: not a string")
                val allowed = schema.getAsJsonArray("enum")?.map { it.asString }
                if (allowed != null && value.asString !in allowed) errors += "$path: ${value.asString} not in enum"
            }
            "integer", "number" -> {
                if (!(value.isJsonPrimitive && value.asJsonPrimitive.isNumber)) return listOf("$path: not a number")
                val number = value.asDouble
                if (schema.get("type").asString == "integer" && Math.rint(number) != number) {
                    errors += "$path: $number is not an integer"
                }
                schema.get("minimum")?.asDouble?.let { if (number < it) errors += "$path: below minimum" }
                schema.get("maximum")?.asDouble?.let { if (number > it) errors += "$path: above maximum" }
            }
            "boolean" -> if (!(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean)) return listOf("$path: not a boolean")
            "null" -> if (!value.isJsonNull) errors += "$path: not null"
            else -> Unit   // no type constraint
        }
        return errors
    }

    companion object {
        fun load(): MapServiceSpec {
            val root = JsonParser.parseString(Fixtures.text("map-service_openapi_subset")).asJsonObject
            val paths = root.getAsJsonObject("paths")
            val schemas = root.getAsJsonObject("components").getAsJsonObject("schemas")
            val operations = mutableListOf<Operation>()
            for ((path, methods) in paths.entrySet()) {
                for ((method, raw) in methods.asJsonObject.entrySet()) {
                    if (!raw.isJsonObject) continue
                    val operation = raw.asJsonObject
                    val parameters = operation.getAsJsonArray("parameters") ?: JsonArray()
                    val query = parameters.map { it.asJsonObject }.filter { it.get("in")?.asString == "query" }
                    val bodyRef = operation.getAsJsonObject("requestBody")
                        ?.getAsJsonObject("content")?.getAsJsonObject("application/json")
                        ?.getAsJsonObject("schema")?.get("\$ref")?.asString
                    val security = operation.getAsJsonArray("security") ?: JsonArray()
                    operations += Operation(
                        path = path,
                        method = method,
                        queryParameters = query.mapNotNull { it.get("name")?.asString }.toSet(),
                        requiredQueryParameters = query.filter { it.get("required")?.asBoolean == true }
                            .mapNotNull { it.get("name")?.asString }.toSet(),
                        requestBodySchema = bodyRef?.substringAfterLast('/'),
                        requiresBearer = security.any { it.isJsonObject && it.asJsonObject.has("HTTPBearer") },
                    )
                }
            }
            return MapServiceSpec(operations, schemas)
        }

        /**
         * Whether a concrete path fits a template; `{param}` segments must be integers, as every
         * map-service path parameter is.
         */
        fun pathMatches(concrete: String, template: String): Boolean {
            val lhs = concrete.split('/')
            val rhs = template.split('/')
            if (lhs.size != rhs.size) return false
            return lhs.zip(rhs).all { (part, pattern) ->
                if (pattern.startsWith("{")) part.toIntOrNull() != null else part == pattern
            }
        }

        /** A JSON value built from Kotlin literals, for validator tests. */
        fun jsonOf(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
            for ((key, value) in pairs) {
                when (value) {
                    is Boolean -> add(key, JsonPrimitive(value))
                    is Number -> add(key, JsonPrimitive(value))
                    is String -> add(key, JsonPrimitive(value))
                    else -> error("unsupported $value")
                }
            }
        }
    }
}
