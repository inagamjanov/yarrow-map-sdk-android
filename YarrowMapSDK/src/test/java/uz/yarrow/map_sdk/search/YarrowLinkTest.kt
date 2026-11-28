// YarrowLink: parsing the links the Yarrow web app copies (the samples below are built the way its
// share code builds them: `URLSearchParams`, so spaces are `+`) and the app scheme, and building
// links the web app reads back. Port of the iOS YarrowLinkTests.

package uz.yarrow.map_sdk.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YarrowLink

class YarrowLinkTest {

    private val bank = Coordinate(latitude = 40.496352, longitude = 68.779913)

    private fun link(text: String): YarrowLink = YarrowLink.parse(text) ?: throw AssertionError("$text did not parse")

    // --- Web samples ---

    @Test
    fun poiLinkAsTheWebCopiesIt() {
        // PoiComponent's share: `${origin}/poi?${new URLSearchParams(route.query)}`: the tapped
        // feature's attributes, then lat / lng.
        val parsed = link(
            "https://map.yarrow.uz/poi?id=291988&name=IPOTEKA-BANK+Guliston+filiali&node_type=bank" +
                "&phone=%2B998+67+225+00+00&working_hours=Mo-Fr+09%3A00-18%3A00&lat=40.496352&lng=68.779913"
        )
        assertEquals(YarrowLink.Place(id = 291988, name = "IPOTEKA-BANK Guliston filiali", nodeType = "bank", coordinate = bank), parsed)
        assertEquals(bank, parsed.coordinate)
    }

    @Test
    fun poiLinkFromSearchAndBusStopRedirect() {
        // A search pick pushes {id, name, node_type, address, lat, lng}.
        assertEquals(
            YarrowLink.Place(id = 19257, name = "Xalq banki", nodeType = "Bus", coordinate = Coordinate(40.4916327, 68.7776123)),
            link("https://map.yarrow.uz/poi?id=19257&name=Xalq+banki&node_type=Bus&address=&lat=40.4916327&lng=68.7776123"),
        )
        assertEquals(
            YarrowLink.Place(id = 19257, name = null, nodeType = "bus_stop", coordinate = null),
            link("https://map.yarrow.uz/poi/busstop?id=19257&node_type=bus_stop&station_id=36979"),
        )
        assertEquals(
            YarrowLink.Place(id = 133847, name = null, nodeType = null, coordinate = null),
            link("https://map.yarrow.uz/search-out-more/133847"),
        )
        assertEquals(
            YarrowLink.Place(id = 133847, name = "Guliston shoh 28", nodeType = null, coordinate = null),
            link("https://map.yarrow.uz/search-out-more/133847?name=Guliston%20shoh%2028"),
        )
    }

    @Test
    fun mapPositionAndBuildingLinks() {
        // shareMapPosition: `?center=${lat},${lng}&z=${zoom}` (4 and 2 decimals).
        assertEquals(
            YarrowLink.Point(Coordinate(41.3111, 69.2797), zoom = 15.5, marker = false),
            link("https://map.yarrow.uz/?center=41.3111,69.2797&z=15.5"),
        )
        assertEquals(
            YarrowLink.Point(Coordinate(41.3111, 69.2797), zoom = 16.0, marker = true),
            link("https://map.yarrow.uz/?center=41.3111,69.2797&z=16&marker=true"),
        )
        assertEquals(
            "a zoom outside 1...22 is dropped, as the web rejects it",
            YarrowLink.Point(Coordinate(41.3111, 69.2797), zoom = null, marker = false),
            link("https://map.yarrow.uz/?center=41.3111,69.2797&z=40"),
        )
        // A building tap pushes {id, lat, lng}.
        assertEquals(
            YarrowLink.Point(Coordinate(40.49, 68.78), zoom = null, marker = true),
            link("https://map.yarrow.uz/building?id=88213&lat=40.49&lng=68.78"),
        )
    }

    @Test
    fun roadmapLinks() {
        // "Send route to phone": aLat, aLng, bLat, bLng, destinationName.
        assertEquals(
            YarrowLink.Route(from = Coordinate(41.3, 69.24), to = Coordinate(40.4964, 68.7799), destinationName = "Shodlik MFY, 59-uy"),
            link("https://map.yarrow.uz/roadmap?aLat=41.3&aLng=69.24&bLat=40.4964&bLng=68.7799&destinationName=Shodlik+MFY%2C+59-uy"),
        )
        // Without geolocation the web routes from "my location".
        assertEquals(
            YarrowLink.Route(from = null, to = Coordinate(40.4964, 68.7799), destinationName = null),
            link("https://map.yarrow.uz/roadmap?bLat=40.4964&bLng=68.7799&destinationName="),
        )
    }

    @Test
    fun searchLinks() {
        assertEquals(
            YarrowLink.Search(query = "dorixona", near = Coordinate(40.49, 68.78)),
            link("https://map.yarrow.uz/?q=dorixona&lat=40.49&lng=68.78&radius=1"),
        )
        // The building card's "Search nearby".
        assertEquals(
            YarrowLink.Search(query = "medical", near = Coordinate(40.49, 68.78)),
            link("https://map.yarrow.uz/?q=medical&category=medical&lat=40.49&lng=68.78&radius=1"),
        )
        assertEquals(
            YarrowLink.Search(query = "аптека", near = null),
            link("https://map.yarrow.uz/?q=%D0%B0%D0%BF%D1%82%D0%B5%D0%BA%D0%B0"),
        )
    }

    @Test
    fun rejectedLinks() {
        val rejected = listOf(
            "https://example.com/poi?id=1",                   // another host
            "https://map.yarrow.uz/profile",                  // not a map link
            "https://map.yarrow.uz/guide/12",                 // the Guide is not supported
            "https://map.yarrow.uz/poi?name=Nothing",         // neither id nor coordinate
            "https://map.yarrow.uz/roadmap?aLat=41&aLng=69",  // no destination
            "https://map.yarrow.uz/?center=91,69&z=12",       // invalid latitude
            "https://map.yarrow.uz/",                         // nothing to open
            "https://map.yarrow.uz/?q=%20%20",                // blank search
            "https://map.yarrow.uz/search-out-more/abc",
            "mailto:info@map.yarrow.uz",
        )
        for (text in rejected) assertNull(text, YarrowLink.parse(text))
    }

    @Test
    fun hostVariantsAndPastedText() {
        assertNotNull(link("http://www.map.yarrow.uz/poi?id=5"))
        assertNotNull(link("HTTPS://MAP.YARROW.UZ/poi?id=5"))
        assertEquals(YarrowLink.Place(id = 5, name = null, nodeType = null, coordinate = null), YarrowLink.fromString("  map.yarrow.uz/poi?id=5  "))
        assertEquals(YarrowLink.Place(id = 5, name = null, nodeType = null, coordinate = null), YarrowLink.fromString("yarrow://poi?id=5"))
        assertNull(YarrowLink.fromString("hello"))
    }

    // --- App scheme ---

    @Test
    fun appSchemeMirrorsTheWebPaths() {
        assertEquals(
            YarrowLink.Place(id = 7, name = null, nodeType = null, coordinate = Coordinate(40.1, 68.2)),
            link("yarrow://poi?id=7&lat=40.1&lng=68.2"),
        )
        assertEquals(
            YarrowLink.Route(from = null, to = Coordinate(40.1, 68.2), destinationName = null),
            link("yarrow://roadmap?bLat=40.1&bLng=68.2"),
        )
        assertEquals(
            YarrowLink.Point(Coordinate(40.1, 68.2), zoom = 12.0, marker = false),
            link("yarrow://map?center=40.1,68.2&z=12"),
        )
        assertEquals(YarrowLink.Search(query = "kafe", near = null), link("yarrow://?q=kafe"))
        assertEquals(YarrowLink.Place(id = 9, name = null, nodeType = null, coordinate = null), link("yarrow://search-out-more/9"))
        assertEquals(
            YarrowLink.Point(Coordinate(40.1, 68.2), zoom = null, marker = true),
            link("yarrow://building?lat=40.1&lng=68.2"),
        )
    }

    // --- Building ---

    @Test
    fun webURLsUseTheWebFormats() {
        assertEquals(
            "https://map.yarrow.uz/poi?id=291988&name=IPOTEKA-BANK&node_type=bank&lat=40.496352&lng=68.779913",
            YarrowLink.Place(id = 291988, name = "IPOTEKA-BANK", nodeType = "bank", coordinate = bank).webURL,
        )
        assertEquals(
            "https://map.yarrow.uz/?center=41.3111,69.2797&z=15.5",
            YarrowLink.Point(Coordinate(41.3111, 69.2797), zoom = 15.5, marker = false).webURL,
        )
        assertEquals(
            "the web needs z to read center",
            "https://map.yarrow.uz/?center=41.3,69.25&z=17&marker=true",
            YarrowLink.Point(Coordinate(41.3, 69.25), zoom = null, marker = true).webURL,
        )
        assertEquals(
            "https://map.yarrow.uz/roadmap?aLat=41.3&aLng=69.24&bLat=40.496352&bLng=68.779913&destinationName=Bank%20%26%20Co",
            YarrowLink.Route(from = Coordinate(41.3, 69.24), to = bank, destinationName = "Bank & Co").webURL,
        )
        assertEquals(
            "https://map.yarrow.uz/roadmap?bLat=40.496352&bLng=68.779913&destinationName=",
            YarrowLink.Route(from = null, to = bank, destinationName = null).webURL,
        )
        assertEquals("https://map.yarrow.uz/?q=kafe%2024%2F7", YarrowLink.Search(query = "kafe 24/7", near = null).webURL)
    }

    @Test
    fun appURLs() {
        assertEquals("yarrow://poi?id=5", YarrowLink.Place(id = 5, name = null, nodeType = null, coordinate = null).appURL)
        assertEquals("yarrow://map?center=1,2&z=3", YarrowLink.Point(Coordinate(1.0, 2.0), zoom = 3.0, marker = false).appURL)
        assertEquals("yarrow://map?q=a%2Bb", YarrowLink.Search(query = "a+b", near = null).appURL)
    }

    @Test
    fun roundTrips() {
        val links = listOf(
            YarrowLink.Place(id = 291988, name = "O'zbekiston «Bank» + Co & Sons #1", nodeType = "bank", coordinate = bank),
            YarrowLink.Place(id = null, name = "Пин", nodeType = null, coordinate = bank),
            YarrowLink.Place(id = 42, name = null, nodeType = "bus_stop", coordinate = null),
            YarrowLink.Point(Coordinate(-33.8688, 151.2093), zoom = 11.25, marker = true),
            YarrowLink.Point(bank, zoom = 3.0, marker = false),
            YarrowLink.Route(from = Coordinate(41.311081, 69.240562), to = bank, destinationName = "Uy = home?"),
            YarrowLink.Route(from = null, to = bank, destinationName = null),
            YarrowLink.Search(query = "аптека 24/7", near = bank),
            YarrowLink.Search(query = "plov", near = null),
        )
        for (original in links) {
            assertEquals(original.webURL, original, YarrowLink.parse(original.webURL))
            assertEquals(original.appURL, original, YarrowLink.parse(original.appURL))
        }
    }

    // --- Parameters beside the cases ---

    @Test
    fun stationIDIsReadAndWrittenBesideThePlace() {
        // A search id is not a station id: the web loads arrivals by `station_id ?? id`.
        val web = "https://map.yarrow.uz/poi?id=290991&name=Uchrashuv&node_type=bus_stop&station_id=36979&lat=40.494238&lng=68.775995"
        assertEquals(36979, YarrowLink.stationID(web))
        assertEquals("a whole number written as a decimal", 36979, YarrowLink.stationID("yarrow://poi/busstop?id=1&station_id=36979.0"))
        assertEquals(7, YarrowLink.stationID("https://map.yarrow.uz/search-out-more/5?station_id=7"))
        assertNull("the search id is not taken for a station", YarrowLink.stationID("https://map.yarrow.uz/poi?id=290991&node_type=bus_stop"))
        assertNull(YarrowLink.stationID("https://map.yarrow.uz/poi?id=1&station_id=abc"))
        assertNull("only place links carry a station", YarrowLink.stationID("https://map.yarrow.uz/?q=x&station_id=7"))
        assertNull(YarrowLink.stationID("https://example.com/poi?station_id=7"))

        val stop = YarrowLink.Place(id = 290991, name = "Uchrashuv", nodeType = "bus_stop", coordinate = Coordinate(40.494238, 68.775995))
        assertEquals(
            "https://map.yarrow.uz/poi?id=290991&name=Uchrashuv&node_type=bus_stop&station_id=36979&lat=40.494238&lng=68.775995",
            stop.webURL(stationID = 36979),
        )
        assertEquals(stop.webURL, stop.webURL(stationID = null))
        assertEquals(stop, YarrowLink.parse(stop.webURL(stationID = 36979)))
        assertEquals(36979, YarrowLink.stationID(stop.webURL(stationID = 36979)))
        assertEquals(36979, YarrowLink.stationID(stop.appURL(stationID = 36979)))
        assertEquals("ignored on other links", "https://map.yarrow.uz/?q=a", YarrowLink.Search(query = "a", near = null).webURL(stationID = 5))
    }

    @Test
    fun categoryIsReadAndWrittenBesideTheSearch() {
        // The building card's "Search nearby" chip.
        val chip = "https://map.yarrow.uz/?q=pharmacy&category=pharmacy&lat=40.49&lng=68.77&radius=1"
        assertEquals(YarrowLink.Search(query = "pharmacy", near = Coordinate(40.49, 68.77)), YarrowLink.parse(chip))
        assertEquals("pharmacy", YarrowLink.category(chip))
        assertEquals("cafe", YarrowLink.category("yarrow://map?category=cafe"))
        assertNull(YarrowLink.category("https://map.yarrow.uz/?q=dorixona"))
        assertNull("a POI's own attributes are not a search filter", YarrowLink.category("https://map.yarrow.uz/poi?id=1&category=bank"))

        val near = Coordinate(40.49, 68.77)
        val search = YarrowLink.Search(query = "pharmacy", near = near)
        assertEquals("https://map.yarrow.uz/?q=pharmacy&category=pharmacy&lat=40.49&lng=68.77", search.webURL(category = "pharmacy"))
        assertEquals("yarrow://map?q=pharmacy&category=pharmacy&lat=40.49&lng=68.77", search.appURL(category = "pharmacy"))
        assertEquals("a blank category is left out", search.webURL, search.webURL(category = "  "))
        assertEquals("pharmacy", YarrowLink.category(search.webURL(category = "pharmacy")))
        assertEquals(
            "ignored on other links",
            "https://map.yarrow.uz/poi?id=1",
            YarrowLink.Place(id = 1, name = null, nodeType = null, coordinate = null).webURL(category = "bank"),
        )
    }

    @Test
    fun coordinatesAreWrittenWithoutExponentsOrTrailingZeros() {
        val tiny = YarrowLink.Point(Coordinate(0.0000001, -0.0000001), zoom = 2.0, marker = false)
        assertEquals("https://map.yarrow.uz/?center=0,0&z=2", tiny.webURL)
    }
}
