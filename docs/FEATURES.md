# YarrowMapSDK: Feature to API Map

Every capability in the SDK and the exact call for it. `controller` is the `YarrowMapController`
you receive from `YarrowMapView { controller -> ... }`.

---

## Setup

| Feature | API |
|---|---|
| Configure SDK (once, at launch) | `YarrowMaps.configure(accessToken = "...", language = "ru", fallback = FallbackPolicy.AUTOMATIC)` |
| Rotate token at runtime | `YarrowMaps.accessToken = "..."` |
| Switch API language | `YarrowMaps.language = "uz"` |
| Gateway/GIS fallback policy | `YarrowMaps.fallbackPolicy = FallbackPolicy.AUTOMATIC / GATEWAY_ONLY / GIS_ONLY` |
| Check configured | `YarrowMaps.isConfigured` |

## Show a map

| Feature | API |
|---|---|
| Show map (Compose) | `YarrowMapView(styleMode = ..., theme = ..., initialCamera = ..., gestures = ...) { controller -> ... }` |
| Base style | `styleMode = StyleMode.STANDARD / SATELLITE / HYBRID` |
| Light / dark theme | `theme = MapTheme.LIGHT / DARK` |
| Initial camera | `initialCamera = CameraPosition(center, zoom, pitch, heading)` (default `CameraPosition.TASHKENT`) |

## Camera

| Feature | API |
|---|---|
| Zoom in / out | `controller.zoomIn()` / `controller.zoomOut()` |
| Set zoom | `controller.setZoom(15.0)` |
| Move camera | `controller.animateCamera(to = coord, zoom = 16.0)` |
| Full move + duration + completion | `controller.animateCamera(to = CameraPosition(...), durationMs = 600) { }` |
| Fly-to arc | `controller.flyTo(CameraPosition(...))` |
| Jump without animation | `controller.setCamera(position, animated = false)` |
| Reset to north | `controller.resetNorth()` |
| 3D tilt | `controller.setPitch(60.0)` |
| Read camera | `controller.camera` |
| Visible region | `controller.visibleBounds` |
| World to screen | `controller.screenPoint(for_ = coord)` |
| Screen to world | `controller.coordinate(x, y)` |
| Coordinate on screen? | `controller.isVisible(coord)` |

## Camera fitting & constraints

| Feature | API |
|---|---|
| Fit a bounding box | `controller.fitBounds(bbox, padding = MapPadding.STANDARD)` |
| Fit coordinates | `controller.fitCoordinates(listOf(a, b, c), MapPadding(all = 60))` |
| Fit a route | `controller.fitRoute(route, MapPadding(top = 120, bottom = 360))` |
| Persistent padding (bottom sheet) | `controller.setCameraPadding(MapPadding(bottom = 300))` |
| Zoom limits | `controller.setZoomLimits(min = 4.0, max = 19.0)` |
| Restrict panning | `controller.setPanBounds(cityBBox)`; `null` lifts it |
| Configure gestures | `controller.setGestures(GestureOptions(zoom, scroll, rotate, pitch))`; presets `GestureOptions.ALL` / `.NONE` |

## Markers

| Feature | API |
|---|---|
| Add marker | `controller.addMarker(Marker(id, image, coordinate, anchor = MarkerAnchor.BOTTOM))` |
| Add many | `controller.addMarkers(list)` |
| Move marker (same id) | `controller.addMarker(Marker(id = "same-id", ...))` |
| Text label under pin | `Marker(..., label = MarkerLabel("Chorsu Bazaar"))` |
| Pop-in animation on add | `Marker(..., popIn = true)` |
| Rotate with map | `Marker(..., rotatesWithMap = true)` |
| Remove | `controller.removeMarker(id)` / `controller.removeAllMarkers()` |
| Marker tap | `controller.onMarkerTap { marker -> }` |
| Animate / glide (vehicles) | `controller.animateMarker(id, to, durationMs = 1000, rotateAlongPath = true) { }` |
| Draggable pin | `Marker(..., draggable = true)` + long-press to pick up |
| Drag events | `controller.onMarkerDragStart / onMarkerDrag / onMarkerDragEnd { id, coord -> }` |
| Callout bubble | `controller.showCallout(at = coord, text = "...")` / `controller.hideCallout()` |

## Marker groups & clustering (POI workloads)

| Feature | API |
|---|---|
| Batched pins + per-item icons | `controller.addMarkerGroup(MarkerGroup(id, items, icon, icons))` |
| Item titles under icons | `MarkerGroup(..., titleStyle = MarkerLabel(""))`; `null` hides titles |
| Clustering | `MarkerGroup(..., clustering = MarkerGroup.Clustering(radius, maxZoom, color, textColor))`; `.STANDARD` preset, `null` off |
| Item tap (userInfo echoed) | `controller.onGroupItemTap { groupId, item -> item.userInfo["..."] }` |
| Remove group | `controller.removeMarkerGroup(id)` / `removeAllMarkerGroups()` |
| Show search results (one-liner) | `controller.showPlaces(page.results)` / `controller.clearPlaces()` |

## Lines, polygons, circles

| Feature | API |
|---|---|
| Polyline (dash, casing, opacity) | `controller.addPolyline(Polyline(id, coords, color, width, dashPattern = listOf(2.0, 1.0), casing = Polyline.Casing()))` |
| Direction arrows on a line | `Polyline(..., directionArrows = true)` |
| Polygon (with holes) | `controller.addPolygon(Polygon(id, ring, fillColor, strokeColor, strokeWidth, opacity, interiorRings = listOf(hole)))` |
| Metric-radius circle | `controller.addCircle(Circle(id, center, radius = 1_500.0))` |
| Remove | `removePolyline / removePolygon / removeCircle (id)` + `removeAll...()` |
| Shape taps | `controller.onPolylineTap / onPolygonTap / onCircleTap { }` |

## Zones (named business areas)

| Feature | API |
|---|---|
| Polygon zone | `Zone(id, coordinates, name = "Park zone", style = Zone.Style(...))?.let { controller.addZone(it) }` |
| Circular zone | `Zone(id, center, radius = 1_500.0, name = "Delivery")` |
| Zone with holes | `Zone(id, coordinates, holes = listOf(innerRing))` |
| Restricted look (red hatch) | `style = Zone.Style.RESTRICTED` |
| Point-inside test | `zone.contains(coord)` / `controller.zone(containing = coord)` |
| Route-crossing test | `zone.intersects(route)` / `controller.zones(crossing = route)` |
| Zone tap | `controller.onZoneTap { zone, coord -> }` |
| Remove / list | `removeZone(id)` / `removeAllZones()` / `controller.zones` |

## Overlays & layers

| Feature | API |
|---|---|
| GeoJSON overlay | `controller.addGeoJson(GeoJsonOverlay(id, geoJsonString, style))` / `removeGeoJson(id)` |
| Data-driven styling (color by property) | `GeoJsonOverlay.Style(fillColorProperty = "availability", fillColorMap = mapOf("free" to "#43A047", "full" to "#E53935"))` |
| GeoJSON tap | `controller.onGeoJsonTap { overlay, coord -> }` |
| Heatmap (weighted) | `controller.addHeatmap(Heatmap(id, points, radius, intensity))` / `Heatmap.fromCoordinates(...)` / `removeHeatmap(id)` |
| Ground / image overlay (lot scheme) | `controller.addImageOverlay(ImageOverlay.fromBounds(id, bitmap, bounds))` / 4-corner constructor / `removeImageOverlay(id)` |
| Custom raster tiles | `controller.addRasterTileLayer(id, "https://.../{z}/{x}/{y}.png", opacity, tileSize)` / `removeRasterTileLayer(id)` |
| Hide base-map POI pins | `controller.setBaseMapPOIsVisible(false)` |
| 3D buildings toggle | `controller.setBuildingsVisible(false)` |
| Clear every annotation | `controller.clearAll()` |

## Base style at runtime

| Feature | API |
|---|---|
| Switch style | `controller.setStyleMode(StyleMode.SATELLITE)`; annotations auto-restore |
| Switch theme | `controller.setTheme(MapTheme.DARK)` |
| Reload | `controller.reloadStyle()` |
| Read a style icon | `place.nodeType?.let { controller.styleImage(named = it) }` |
| Style-loaded event | `controller.onStyleLoaded { }` |

## Routes on the map

| Feature | API |
|---|---|
| Fetch + draw (callback) | `controller.addRoute(from, to, profile = RouteProfile.CAR) { result -> }` |
| Fetch + draw (suspend) | `val route = controller.addRoute(from, to)` |
| Draw a fetched route | `controller.drawRoute(route, highlighted = leg)` |
| Tap a leg to re-highlight | `controller.onRouteTap { coord, leg -> controller.drawRoute(route, leg) }` |
| Clear | `controller.clearRoutes()` |

## User location

| Feature | API |
|---|---|
| Show puck | `controller.showUserLocation()` |
| Follow / compass-follow | `controller.setUserTracking(UserTrackingMode.FOLLOW / FOLLOW_WITH_HEADING)` |
| Stop following | `controller.stopUserTracking()` |
| Recenter | `controller.recenterOnUser()` |
| Last position | `controller.userLocation` |

## Tracking, geofencing, guidance

| Feature | API |
|---|---|
| Geofencing (enter/exit/dwell) | `GeofenceTracker(dwellMillis).addCircular(id, center, radius)` / `.add(zone)`; `onEvent = { }`; feed `update(coord)` |
| Manage fences | `tracker.remove(id)` / `tracker.clear()` / `tracker.fences` |
| Route progress / off-route | `RouteTracker(route, offRouteToleranceMeters).update(location)` returns `Progress`: `distanceRemainingMeters`, `durationRemainingSeconds`, `fraction`, `nearestPoint`, `currentStep`, `isOffRoute` |
| Record a track | `TrackRecorder().record(coord)`; `samples`, `coordinates()`, `distanceMeters`, `durationMs`, `toGeoJson()`, `clear()` |
| Play a track back | `controller.playTrack(track, durationMs, onProgress = { }) { }` / `controller.stopTrackPlayback()` |

## Map events

| Feature | API |
|---|---|
| Tap on empty map | `controller.onTap { coord -> }` |
| Long press | `controller.onLongPress { coord -> }` |
| Base-map POI tap | `controller.onPlaceTap { coord, placePoint -> }` |
| Building tap | `controller.onBuildingTap { coord, building -> }` |
| Camera change (user gestures only) | `controller.onCameraChange { change -> }` |
| Camera settled | `controller.onMapIdle { camera -> }` |
| Debug layer dump | `controller.logLayers()` |

## Snapshot

| Feature | API |
|---|---|
| Viewport to Bitmap | `controller.snapshot { bitmap -> }` / `controller.snapshot(width = 600, height = 400) { }` |

## Search & geocoding: `SearchManager()` / `GeocodingManager()`

| Feature | API |
|---|---|
| POI search (paged, filters) | `SearchManager().search("кофе", SearchOptions(near, radius, bbox, category, tags, city, country, sortBy, page, pageSize))` |
| Autosuggest | `SearchManager().suggest("kof", near)` |
| Place detail | `SearchManager().placeDetail(id = 47625)` |
| Place boundary polygon | `SearchManager().boundary(id = 47625)` |
| Forward geocode (best match) | `SearchManager().forwardGeocode("Amir Temur 1", near)` |
| Search in visible region | `SearchManager().searchInBounds(query, controller.visibleBounds)` |
| Search along a route | `SearchManager().searchAlongRoute("аптека", route, corridorKm = 1.0)` |
| Reverse geocode | `GeocodingManager().reverse(coord)` -> `address.formatted` |
| Forward geocode (candidates) | `GeocodingManager().forward("Amir Temur 1", near)` |
| Batch geocode (import) | `GeocodingManager().batchForward(queries)` / `.batchReverse(coords)` |

## Routing & dispatch: `RoutingManager()` / `DistanceMatrixManager()`

| Feature | API |
|---|---|
| Route A to B | `RoutingManager().route(from, to, RouteProfile.CAR / FOOT / BICYCLE)` |
| Multi-stop route | `RoutingManager().route(waypoints = listOf(a, via, b), profile)` |
| Legacy string profile | `RoutingManager().route(waypoints, "driving")` |
| Distance / ETA per leg | `route.legs[i].distance / .duration`; turn-by-turn in `route.directions` |
| Distance matrix (dispatch) | `DistanceMatrixManager().matrix(sources, destinations, profile)` |
| Optimize stop order (TSP) | `DistanceMatrixManager().optimizeOrder(start, stops)` -> visiting order (max 10 stops) |

## Weather: `WeatherManager()`

| Feature | API |
|---|---|
| Forecast at a point | `WeatherManager().forecast(at = coord)` -> `forecast.current?.main?.temp` |

## Transit: `TransitManager()`

| Feature | API |
|---|---|
| Live bus arrivals at a stop | `TransitManager().busArrivals(busStopId)` -> `List<BusArrival>` (`route`, `minutesToArrival`, `raw`) |
| Bus-stop details | `SearchManager().placeDetail(id, isBusStop = true)` |

## Map editor / incidents: `MapEditorManager { userToken }`

| Feature | API |
|---|---|
| Report an incident | `editor.reportIncident(IncidentCategory.ROAD_CLOSED, at, comment, placeId, placeName)` |
| Generic suggestion | `editor.createSuggestion(SuggestionDraft(action = SuggestionAction.UPDATE, ...))` |
| Read | `editor.suggestions()` / `mySuggestions()` / `suggestions(withStatus = "pending")` / `suggestion(id)` |
| Counts | `editor.suggestionCount()` / `suggestionCounts()` |
| Update / delete | `editor.updateSuggestion(id, draft, status, rejectReason)` / `editor.deleteSuggestion(id)` |

## Offline maps: `OfflineMapManager(context)`

| Feature | API |
|---|---|
| Download a region | `offline.download(name, bounds, minZoom, maxZoom, styleMode, theme, onProgress = { f -> }) { result -> }` |
| List stored regions | `offline.regions { result -> }` -> `List<OfflineRegionInfo>` (`id`, `name`) |
| Delete a region | `offline.delete(regionId) { result -> }` (the `Long` id from `regions`) |

## Errors

| Feature | API |
|---|---|
| Typed errors (suspend API throws) | `YarrowError.NotConfigured / InvalidURL / Network / Http / Decoding / NoResults / Unsupported` |
| Callback results | `YarrowResult<T>` -> `.onSuccess { } .onFailure { }` |

---

**Not in the SDK (needs backend/vendor work):** live traffic & transit layers, transit/truck routing
profiles, isochrones, server map-matching, voice turn-by-turn / Android Auto, indoor floor plans,
street view.

## See also

- [README](README.md) - documentation index and reading order
- [Getting Started](getting-started.md) - installation and first map
- [Map & Camera](map-and-camera.md), [Annotations & Overlays](annotations.md) - the controller API in depth
- [Error Handling](error-handling.md) - `YarrowError`, `YarrowResult`, threading
