//
//  WeatherManager.kt
//  YarrowMapSDK
//
//  Current-conditions / short forecast for a coordinate, from the GIS weather endpoint.
//

package uz.yarrow.map_sdk.service

import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YForecast
import uz.yarrow.map_sdk.support.YarrowResult

class WeatherManager {

    private val transport = Transport()

    suspend fun forecast(at: Coordinate? = null): YForecast {
        val lang = YarrowMaps.configurationOrNull?.language ?: "ru"
        return transport.send(Endpoint.weather(lat = at?.latitude, lng = at?.longitude, lang = lang))
    }

    fun forecast(at: Coordinate? = null, callback: (YarrowResult<YForecast>) -> Unit) {
        runCallback(callback) { forecast(at) }
    }
}
