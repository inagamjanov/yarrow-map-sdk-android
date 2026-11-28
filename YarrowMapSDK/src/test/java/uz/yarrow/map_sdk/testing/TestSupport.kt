// Shared test plumbing: fixture loading (real API responses captured from the live backend and
// shared with the iOS SDK's tests) and a MockWebServer that stands in for both SDK hosts.

package uz.yarrow.map_sdk.testing

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import uz.yarrow.map_sdk.core.YarrowMaps
import java.util.concurrent.TimeUnit

/** Reads `src/test/resources/fixtures/<name>.json`. */
object Fixtures {
    fun text(name: String): String {
        val resource = Fixtures::class.java.classLoader?.getResource("fixtures/$name.json")
            ?: error("missing fixture $name.json")
        return resource.readText()
    }
}

/**
 * A local HTTP server that the SDK is configured against: the gateway is `<server>/api/` and the
 * legacy GIS host is `<server>/gis/`. Enqueue responses, run the call, then inspect
 * [takeRequest]. Close it (use `use { }`) to shut the server down.
 */
class StubServer(
    accessToken: String = "test-key",
    language: String = "ru",
    fallback: YarrowMaps.FallbackPolicy = YarrowMaps.FallbackPolicy.AUTOMATIC,
) : AutoCloseable {

    val server = MockWebServer().apply { start() }

    init {
        YarrowMaps.configure(
            YarrowMaps.Configuration(
                accessToken = accessToken,
                language = language,
                hosts = YarrowMaps.Hosts(
                    gateway = server.url("/api/").toString(),
                    gis = server.url("/gis/").toString(),
                ),
                fallback = fallback,
            )
        )
    }

    fun enqueue(body: String, code: Int = 200): StubServer = apply {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
    }

    fun enqueueFixture(name: String, code: Int = 200): StubServer = enqueue(Fixtures.text(name), code)

    /** The next recorded request, failing the test if none arrives within 5 s. */
    fun takeRequest(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS) ?: error("no request was sent")

    val requestCount: Int get() = server.requestCount

    override fun close() = server.shutdown()
}
