// Current conditions / short forecast for a coordinate, from the GIS weather endpoint.

package uz.yarrow.map_sdk.service

import com.google.gson.JsonElement
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YForecast
import uz.yarrow.map_sdk.model.YForecastDecoder
import uz.yarrow.map_sdk.support.YarrowResult

/**
 * Current conditions and a short forecast (`GET gis.yarrow.uz/api/weather/`), in the SDK's
 * language.
 *
 * ```
 * val forecast = WeatherManager().forecast(at = Coordinate(41.31, 69.28))
 * val now = forecast.current   // temperature in now.main.temp, icon in now.condition?.icon
 * ```
 *
 * Failures surface as `YarrowError`; a body without the forecast's required fields throws
 * `YarrowError.Decoding`.
 */
class WeatherManager {

    private val transport = Transport()

    /** The forecast at [at]. When [at] is `null` no coordinate is sent and the backend picks the location. */
    suspend fun forecast(at: Coordinate? = null): YForecast {
        val lang = YarrowMaps.configurationOrNull?.language ?: "ru"
        val json = transport.send<JsonElement?>(Endpoint.weather(lat = at?.latitude, lng = at?.longitude, lang = lang))
        return YForecastDecoder.decode(json)
    }

    /** Callback overload of [forecast]; delivered on the main thread. */
    fun forecast(at: Coordinate? = null, callback: (YarrowResult<YForecast>) -> Unit) {
        runCallback(callback) { forecast(at) }
    }
}
