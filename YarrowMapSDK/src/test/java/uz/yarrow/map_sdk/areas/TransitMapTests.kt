// Transit on the map, and the station resolver a tapped bus stop goes through. Ports
// TransitTests.testVehicleMarkersSurviveAnyHeading (the items showTransitVehicles draws) and
// PlaceContactsTests.testStationResolverPrefersTheSameNameNearby (TransitManager.station), left out
// of the services and search slices.

package uz.yarrow.map_sdk.areas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.map.YarrowMapController
import uz.yarrow.map_sdk.map.transitVehicleItems
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.TransitStation
import uz.yarrow.map_sdk.model.TransitVehicle
import uz.yarrow.map_sdk.service.TransitManager

class TransitMapTests {

    @Test
    fun testVehicleMarkersSurviveAnyHeading() {
        // Host-built vehicles can carry any heading; converting NaN, infinity or 1e300 straight to a
        // sector index traps on iOS and is meaningless in Kotlin.
        val headings: List<Double?> = listOf(
            null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e300, -1e300,
            -90.0, 725.0, 22.5, 359.9, -1e-20,
        )
        val vehicles = headings.mapIndexed { index, heading ->
            TransitVehicle(id = "v$index", coordinate = Coordinate(latitude = 40.5, longitude = 68.7), heading = heading)
        }
        val items = YarrowMapController.transitVehicleItems(vehicles, groupId = "g", headingIcons = true)
        val icons = items.map { it.icon }
        assertEquals("no heading pointer without a finite heading", listOf<String?>(null, null, null, null), icons.subList(0, 4))
        val variants = (0 until 8).map { "heading-$it" }.toSet()
        assertTrue("1e300 is folded into a real sector", icons[4] in variants)
        assertTrue("-1e300 is folded into a real sector", icons[5] in variants)
        assertEquals(listOf("heading-6", "heading-0", "heading-1", "heading-0", "heading-0"), icons.subList(6, icons.size))

        val custom = YarrowMapController.transitVehicleItems(vehicles, groupId = "g", headingIcons = false)
        assertTrue("a custom icon has no heading variants", custom.all { it.icon == null })
        assertEquals("g-v0", custom.first().id)
    }

    @Test
    fun testStationResolverPrefersTheSameNameNearby() {
        val place = Coordinate(latitude = 40.494238, longitude = 68.775995)
        val stations = listOf(
            TransitStation(id = 1, name = "Bozor", coordinate = place.destination(meters = 10.0, bearing = 90.0)),
            TransitStation(id = 36979, name = "Uchrashuv bekati", coordinate = place.destination(meters = 35.0, bearing = 0.0)),
            TransitStation(id = 3, name = "Uchrashuv bekati", coordinate = place.destination(meters = 400.0, bearing = 0.0)),
        )
        assertEquals(
            "the same name wins over a nearer stop; \"bekati\" is ignored",
            36979, TransitManager.stationIn(stations, near = place, named = "Uchrashuv", within = 60.0)?.id,
        )
        assertEquals(
            "no name match: the nearest",
            1, TransitManager.stationIn(stations, near = place, named = "Xalq banki", within = 60.0)?.id,
        )
        assertEquals(1, TransitManager.stationIn(stations, near = place, named = null, within = 60.0)?.id)
        assertNull(
            TransitManager.stationIn(
                stations, near = place.destination(meters = 2000.0, bearing = 180.0), named = "Uchrashuv", within = 60.0,
            ),
        )
    }

    // --- Android: the tap data README promises ---

    @Test
    fun testVehicleItemsCarryWhatATapNeeds() {
        val vehicles = listOf(
            TransitVehicle(
                id = "862531", plateNumber = "20069YAA", routeId = 3015, routeNumber = "9",
                coordinate = Coordinate(latitude = 40.49, longitude = 68.78), heading = 90.0,
            ),
            TransitVehicle(id = "862532", coordinate = Coordinate(latitude = 40.5, longitude = 68.79)),
        )
        val items = YarrowMapController.transitVehicleItems(vehicles, groupId = "yarrow-transit-vehicles", headingIcons = true)
        assertEquals("yarrow-transit-vehicles-862531", items[0].id)
        assertEquals("the route number is the title", "9", items[0].title)
        assertEquals("heading-2", items[0].icon)
        assertEquals(mapOf("vehicleID" to "862531", "routeID" to "3015", "plateNumber" to "20069YAA"), items[0].userInfo)
        assertEquals("only what is known", mapOf("vehicleID" to "862532"), items[1].userInfo)
        assertNull(items[1].title)
    }
}
