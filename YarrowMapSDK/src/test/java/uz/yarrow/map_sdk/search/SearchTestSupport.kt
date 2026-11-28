// Test plumbing for the search slice: a stub gateway that answers every request through a handler
// and records what was sent (the iOS tests' CoreAPIStubProtocol), plus small assertion helpers.

package uz.yarrow.map_sdk.search

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.testing.Fixtures
import uz.yarrow.map_sdk.testing.StubServer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The SDK configured against a local server (key `test-key`, language `ru`, `GATEWAY_ONLY` like
 * the iOS core tests) whose every answer comes from [handler]. Close it (`use { }`) to stop it.
 */
internal class CoreStub(
    fallback: YarrowMaps.FallbackPolicy = YarrowMaps.FallbackPolicy.GATEWAY_ONLY,
) : AutoCloseable {

    private val stub = StubServer(accessToken = "test-key", language = "ru", fallback = fallback)
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()

    /** Answers a request; the default is a 599 "no stub". */
    @Volatile
    var handler: (RecordedRequest) -> MockResponse = { json("""{"detail":"no stub"}""", code = 599) }

    init {
        stub.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded.add(request)
                return handler(request)
            }
        }
    }

    /** Every request that reached the server, in order. */
    val requests: List<RecordedRequest>
        get() = recorded.toList()

    override fun close() = stub.close()
}

/** A JSON reply. */
internal fun json(body: String, code: Int = 200): MockResponse =
    MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

/** A fixture reply (`src/test/resources/fixtures/<name>.json`). */
internal fun fixture(name: String, code: Int = 200): MockResponse = json(Fixtures.text(name), code)

/** The decoded value of a query parameter. */
internal fun RecordedRequest.query(name: String): String? = requestUrl?.queryParameter(name)

/** Every query parameter name. */
internal val RecordedRequest.queryNames: Set<String>
    get() = requestUrl?.queryParameterNames ?: emptySet()

/** The percent-encoded path, without the query. */
internal val RecordedRequest.urlPath: String?
    get() = requestUrl?.encodedPath

/** Runs [block] (which may suspend when called from a coroutine) and returns the [E] it throws. */
internal inline fun <reified E : Throwable> expectFailure(message: String = "", block: () -> Unit): E {
    try {
        block()
    } catch (e: Throwable) {
        if (e is E) return e
        throw AssertionError("$message expected ${E::class.java.simpleName}, got ${e::class.java.simpleName}: ${e.message}", e)
    }
    throw AssertionError("$message expected ${E::class.java.simpleName}, nothing was thrown")
}
