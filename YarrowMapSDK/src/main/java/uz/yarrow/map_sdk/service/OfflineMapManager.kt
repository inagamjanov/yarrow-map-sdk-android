//
//  OfflineMapManager.kt
//  YarrowMapSDK
//
//  Offline map regions: download a bounding box for a zoom range so the base map keeps rendering
//  without connectivity. Wraps MapLibre's OfflineManager (ambient tile cache + named regions).
//
//      val offline = OfflineMapManager(context)
//      offline.download("Tashkent center", bounds, minZoom = 11.0, maxZoom = 15.0,
//          onProgress = { fraction -> … }) { result -> … }
//      offline.regions { result -> … }
//      offline.delete(regionId) { result -> … }
//

package uz.yarrow.map_sdk.service

import android.content.Context
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.map.StyleMode
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.support.YarrowResult

/** A stored offline region. */
data class OfflineRegionInfo(val id: Long, val name: String)

class OfflineMapManager(context: Context) {

    private val manager = OfflineManager.getInstance(context.applicationContext)
    private val pixelRatio = context.resources.displayMetrics.density

    /**
     * Downloads the base-map tiles covering [bounds] for the zoom range, stored under [name].
     * [onProgress] receives 0…1; [callback] fires once with the created region or an error.
     * Keep the zoom range tight — tile counts grow exponentially with maxZoom.
     */
    fun download(
        name: String,
        bounds: BBox,
        minZoom: Double = 10.0,
        maxZoom: Double = 15.0,
        styleMode: StyleMode = StyleMode.STANDARD,
        theme: MapTheme = MapTheme.LIGHT,
        onProgress: ((Double) -> Unit)? = null,
        callback: (YarrowResult<OfflineRegionInfo>) -> Unit,
    ) {
        val definition = OfflineTilePyramidRegionDefinition(
            StyleProvider.styleUrl(styleMode, theme),
            LatLngBounds.Builder()
                .include(LatLng(bounds.maxLatitude, bounds.maxLongitude))
                .include(LatLng(bounds.minLatitude, bounds.minLongitude))
                .build(),
            minZoom,
            maxZoom,
            pixelRatio,
        )

        manager.createOfflineRegion(
            definition,
            name.toByteArray(Charsets.UTF_8),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    var finished = false
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            if (finished) return
                            if (status.requiredResourceCount > 0) {
                                onProgress?.invoke(
                                    status.completedResourceCount.toDouble() / status.requiredResourceCount
                                )
                            }
                            if (status.isComplete) {
                                finished = true
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                offlineRegion.setObserver(null)
                                callback(YarrowResult.Success(OfflineRegionInfo(offlineRegion.id, name)))
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            if (finished) return
                            finished = true
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            offlineRegion.setObserver(null)
                            callback(
                                YarrowResult.Failure(
                                    YarrowError.Network("${error.reason}: ${error.message}")
                                )
                            )
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            if (finished) return
                            finished = true
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            offlineRegion.setObserver(null)
                            callback(
                                YarrowResult.Failure(
                                    YarrowError.Unsupported("Offline tile limit exceeded ($limit tiles)")
                                )
                            )
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    callback(YarrowResult.Failure(YarrowError.Network(error)))
                }
            },
        )
    }

    /** Lists the stored offline regions. */
    fun regions(callback: (YarrowResult<List<OfflineRegionInfo>>) -> Unit) {
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val infos = (offlineRegions ?: emptyArray()).map { region ->
                    OfflineRegionInfo(
                        id = region.id,
                        name = runCatching { String(region.metadata, Charsets.UTF_8) }.getOrDefault(""),
                    )
                }
                callback(YarrowResult.Success(infos))
            }

            override fun onError(error: String) {
                callback(YarrowResult.Failure(YarrowError.Network(error)))
            }
        })
    }

    /** Deletes a stored region (frees its tiles unless shared with another region). */
    fun delete(regionId: Long, callback: (YarrowResult<Unit>) -> Unit) {
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val region = offlineRegions?.firstOrNull { it.id == regionId }
                if (region == null) {
                    callback(YarrowResult.Failure(YarrowError.NoResults))
                    return
                }
                region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                    override fun onDelete() = callback(YarrowResult.Success(Unit))
                    override fun onError(error: String) =
                        callback(YarrowResult.Failure(YarrowError.Network(error)))
                })
            }

            override fun onError(error: String) {
                callback(YarrowResult.Failure(YarrowError.Network(error)))
            }
        })
    }
}
