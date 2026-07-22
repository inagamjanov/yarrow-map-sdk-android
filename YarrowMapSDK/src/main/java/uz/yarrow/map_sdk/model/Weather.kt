// Weather models returned by WeatherManager. Decoded straight from the GIS weather endpoint,
// which serves an OpenWeather-style payload.

package uz.yarrow.map_sdk.model

import com.google.gson.annotations.SerializedName

data class YForecast(
    val list: List<YForecastEntry>,
) {
    /** The nearest forecast entry (the first one the endpoint returns). */
    val current: YForecastEntry?
        get() = list.firstOrNull()
}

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
