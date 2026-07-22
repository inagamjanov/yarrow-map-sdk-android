//
//  TrackRecorder.kt
//  YarrowMapSDK
//
//  Records a movement track (fleet history, trip traces): timestamped samples, total distance and
//  duration, and GeoJSON export. Play a recorded track back with `YarrowMapController.playTrack`.
//

package uz.yarrow.map_sdk.service

import uz.yarrow.map_sdk.model.Coordinate

class TrackRecorder {

    data class Sample(val coordinate: Coordinate, val timestampMs: Long)

    private val _samples = mutableListOf<Sample>()

    val samples: List<Sample>
        get() = _samples.toList()

    /** Appends a location sample. */
    fun record(coordinate: Coordinate, timestampMs: Long = System.currentTimeMillis()) {
        _samples.add(Sample(coordinate, timestampMs))
    }

    /** The recorded path as bare coordinates (for `playTrack` / `addPolyline`). */
    fun coordinates(): List<Coordinate> = _samples.map { it.coordinate }

    /** Total recorded distance, in meters. */
    val distanceMeters: Double
        get() = _samples.zipWithNext().sumOf { (a, b) -> a.coordinate.distance(b.coordinate) }

    /** Time between the first and last sample, in milliseconds. */
    val durationMs: Long
        get() = if (_samples.size < 2) 0 else _samples.last().timestampMs - _samples.first().timestampMs

    fun clear() = _samples.clear()

    /** The track as a GeoJSON LineString Feature (renderable via `GeoJsonOverlay`). */
    fun toGeoJson(): String {
        val coords = _samples.joinToString(",") { "[${it.coordinate.longitude},${it.coordinate.latitude}]" }
        return """{"type":"Feature","properties":{"samples":${_samples.size}},""" +
            """"geometry":{"type":"LineString","coordinates":[$coords]}}"""
    }
}
