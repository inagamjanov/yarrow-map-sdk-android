//
//  Weather.kt
//  YarrowMapSDK
//
//  Public weather models returned by WeatherManager. Decoded directly from the GIS weather endpoint
//  (OpenWeather-style payload), so field names use @SerializedName to match the wire shape.
//

package uz.yarrow.map_sdk.model

import com.google.gson.annotations.SerializedName

// MARK: - YForecast
data class YForecast(
    val list: List<YForecastEntry>,
) {
    /** The nearest forecast entry (the first one the endpoint returns). */
    val current: YForecastEntry?
        get() = list.firstOrNull()
}

// MARK: - YForecastEntry
data class YForecastEntry(
    val dt: Long,
    val main: YWeatherMetrics,
    val weather: List<YWeatherCondition>,
    val clouds: YWeatherClouds? = null,
    val wind: YWeatherWind? = null,
    val visibility: Int? = null,
    val pop: Double? = null,
) {
    /** The primary condition (icon / description). */
    val condition: YWeatherCondition?
        get() = weather.firstOrNull()
}

// MARK: - Components
data class YWeatherMetrics(
    val temp: Double,
    @SerializedName("feels_like") val feelsLike: Double,
    @SerializedName("temp_min") val tempMin: Double,
    @SerializedName("temp_max") val tempMax: Double,
    val pressure: Int? = null,
    val humidity: Int? = null,
)

data class YWeatherCondition(
    val id: Int,
    val main: String,
    val description: String,
    val icon: String,
)

data class YWeatherClouds(val all: Int)

data class YWeatherWind(
    val speed: Double,
    val deg: Int? = null,
    val gust: Double? = null,
)
