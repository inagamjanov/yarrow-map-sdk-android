// The dark style URL (port of testDarkThemeLoadsTheDarkGISStyleForStandardOnly from the iOS
// PlaceContactsTests, which tests StyleProvider) and the weather request and strict forecast
// decoding (Android checks; iOS has no weather test).

package uz.yarrow.map_sdk.services

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.map.StyleMode
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.service.StyleProvider
import uz.yarrow.map_sdk.service.WeatherManager
import uz.yarrow.map_sdk.testing.StubServer

class StyleAndWeatherTest {

    // --- Dark style ---

    @Test
    fun darkThemeLoadsTheDarkGisStyleForStandardOnly() {
        val hosts = YarrowMaps.Hosts.DEFAULT
        assertEquals(
            "the web app's dark style URL",
            "https://gis.yarrow.uz/styles/?dark=true", StyleProvider.gisStyleUrl(StyleMode.STANDARD, MapTheme.DARK, hosts),
        )
        assertEquals("https://gis.yarrow.uz/styles/", StyleProvider.gisStyleUrl(StyleMode.STANDARD, MapTheme.LIGHT, hosts))
        assertEquals("https://gis.yarrow.uz/styles/satellite/", StyleProvider.gisStyleUrl(StyleMode.SATELLITE, MapTheme.DARK, hosts))
        assertEquals("https://gis.yarrow.uz/styles/hybrid/", StyleProvider.gisStyleUrl(StyleMode.HYBRID, MapTheme.DARK, hosts))

        // The resolved URL under the production policy (AUTOMATIC -> GIS).
        YarrowMaps.configure(YarrowMaps.Configuration(accessToken = "k", fallback = YarrowMaps.FallbackPolicy.AUTOMATIC))
        assertEquals("https://gis.yarrow.uz/styles/?dark=true", StyleProvider.styleUrl(StyleMode.STANDARD, MapTheme.DARK))
        // The metered gateway style keeps sending the theme as a parameter.
        YarrowMaps.configure(YarrowMaps.Configuration(accessToken = "k", fallback = YarrowMaps.FallbackPolicy.GATEWAY_ONLY))
        val gateway = StyleProvider.styleUrl(StyleMode.STANDARD, MapTheme.DARK).toHttpUrl()
        assertEquals("dark", gateway.queryParameter("theme"))
    }

    // --- Weather ---

    private val forecastBody = """
        {"success": true, "message": "", "data": {"list": [
          {"dt": 1790244930, "main": {"temp": 21.5, "feels_like": 20.9, "temp_min": 19.0, "temp_max": 23.25,
           "pressure": 1012.0, "humidity": 40},
           "weather": [{"id": 800, "main": "Clear", "description": "ясно", "icon": "01d"}],
           "clouds": {"all": 0}, "wind": {"speed": 3.4, "deg": 250}, "visibility": 10000, "pop": 0}
        ]}}
    """

    @Test
    fun forecastRequestAndDecoding() = runBlocking {
        StubServer(language = "uz").use { stub ->
            stub.respond { json(forecastBody) }
            val forecast = WeatherManager().forecast(at = Coordinate(latitude = 41.31, longitude = 69.28))
            val now = forecast.current ?: error("no entry")
            assertEquals(1790244930L, now.dt)
            assertEquals(21.5, now.main.temp, 0.0)
            assertEquals(20.9, now.main.feelsLike, 0.0)
            assertEquals("whole numbers written with a fraction are integers", 1012, now.main.pressure)
            assertEquals("01d", now.condition?.icon)
            assertEquals(0, now.clouds?.all)
            assertEquals(250, now.wind?.deg)
            assertEquals(10000, now.visibility)
            assertEquals(0.0, now.pop ?: -1.0, 0.0)

            val sent = stub.requests().first()
            assertEquals("/gis/api/weather/", sent.encodedPath)
            assertEquals(mapOf("lang" to "uz", "lat" to "41.31", "lng" to "69.28"), sent.query)
            assertFalse("the GIS weather endpoint takes no api_key", sent.query.containsKey("api_key"))
        }
    }

    @Test
    fun forecastWithoutItsRequiredFieldsIsADecodingError() = runBlocking {
        val broken = listOf(
            """{"success": true, "data": {}}""",
            """{"list": [{"dt": 1, "weather": []}]}""",
            """{"list": [{"dt": 1, "main": {"temp": 1, "feels_like": 1, "temp_min": 1, "temp_max": 1}, "weather": [{"id": 1}]}]}""",
            """{"list": [{"dt": 1, "main": {"temp": "1", "feels_like": 1, "temp_min": 1, "temp_max": 1}, "weather": []}]}""",
            """{"list": [{"dt": 1, "main": {"temp": 1, "feels_like": 1, "temp_min": 1, "temp_max": 1, "pressure": 1012.5}, "weather": []}]}""",
        )
        for (body in broken) {
            StubServer().use { stub ->
                stub.respond { json(body) }
                val error = yarrowError { WeatherManager().forecast() }
                assertTrue("$body: unexpected $error", error is YarrowError.Decoding)
            }
        }
    }
}
