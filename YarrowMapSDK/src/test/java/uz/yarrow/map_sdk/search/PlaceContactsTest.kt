// Place contacts (phones, website, hours, socials, rating), bus-stop station ids and address lines,
// from tapped map POIs (PlacePoint, vector-tile attributes) and from /api/search (YPlace),
// including the GeoJSON detail shape the Yarrow web app also reads. Port of the iOS
// PlaceContactsTests (the station resolver is in areas/TransitMapTests.kt; the dark-style and
// compass cases belong to other slices).
//
// Tile attributes are flat scalars, so the POI samples serialize lists and objects into strings
// the way an MVT feature has to.

package uz.yarrow.map_sdk.search

import com.google.gson.Gson
import com.google.gson.JsonParseException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.PlaceContact
import uz.yarrow.map_sdk.model.PlacePoint
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.service.SearchManager

class PlaceContactsTest {

    private fun point(json: String): PlacePoint = Gson().fromJson(json, PlacePoint::class.java)

    // --- PlacePoint (tile attributes) ---

    @Test
    fun placePointReadsSerializedTileAttributes() {
        val place = point(
            """
            {"id": 5021, "name": "Pharmacy 24", "node_type": "pharmacy", "address": "Navoiy ko'chasi 5",
             "phone": "[\"+998 71 200-00-00\", \"+998 90 111 22 33\"]", "website": "apteka.uz",
             "working_hours": "24/7", "socials": "{\"telegram\": \"@apteka_uz\", \"tiktok\": \"apteka\"}",
             "rating": "4.5", "reviews_count": "17", "distance": 0.4}
            """
        )
        assertEquals(5021, place.id)
        assertEquals(listOf("+998 71 200-00-00", "+998 90 111 22 33"), place.phones)
        assertEquals("https://apteka.uz", place.websiteURL)
        assertEquals("24/7", place.workingHours)
        assertEquals(true, place.openingHours?.is24x7)
        assertEquals("@apteka_uz", place.socials?.telegram)
        assertEquals("https://t.me/apteka_uz", place.socialLinks["telegram"])
        assertEquals("https://tiktok.com/@apteka", place.socialLinks["tiktok"])
        assertEquals(4.5f, place.rating)
        assertEquals(17, place.reviewsCount)
        assertFalse(place.isBusStop)
        assertNull(place.stationID)
    }

    @Test
    fun placePointKeepsTheOriginalArrayAndObjectShapes() {
        val place = point(
            """
            {"id": 7, "phone": ["+998 71 1", "+998 71 1", " "], "socials": {"instagram": "https://instagram.com/x"},
             "rating": 4, "reviews_count": 3}
            """
        )
        assertEquals("blanks and duplicates dropped", listOf("+998 71 1"), place.phone)
        assertEquals("https://instagram.com/x", place.socials?.instagram)
        assertEquals(mapOf("instagram" to "https://instagram.com/x"), place.socialLinks)
        assertEquals(3, place.reviewsCount)
    }

    @Test
    fun placePointNoLongerFailsOnAWrongTypedContactField() {
        // A plain-string phone used to fail the whole decode, so the tap fell through to the
        // building / bare-map handler.
        val place = point("""{"id": 9, "name": "Kafe", "phone": "+998 71 200 00 00; +998 71 200 00 01", "rating": "n/a"}""")
        assertEquals(listOf("+998 71 200 00 00", "+998 71 200 00 01"), place.phones)
        assertNull(place.rating)
    }

    @Test
    fun placePointIDStaysStrict() {
        // Labels and buildings with a text id must not become POIs.
        expectFailure<JsonParseException> { point("""{"id": "12", "name": "Label"}""") }
        expectFailure<JsonParseException> { point("""{"name": "No id"}""") }
        expectFailure<JsonParseException> { point("""{"id": 1.5}""") }
        assertEquals(12, point("""{"id": 12.0}""").id)
    }

    @Test
    fun busStopStationIDFollowsTheWebRule() {
        val withStation = point("""{"id": 19257, "node_type": "bus_stop", "station_id": "36979"}""")
        assertTrue(withStation.isBusStop)
        assertEquals("station_id wins", 36979, withStation.stationID)

        val withoutStation = point("""{"id": 19257, "node_type": "bus_stop"}""")
        assertEquals("station_id ?: id", 19257, withoutStation.stationID)

        val cafe = point("""{"id": 3, "node_type": "cafe"}""")
        assertNull(cafe.stationID)
        assertEquals(4, PlacePoint(id = 4, nodeType = "bus_stop").stationID)
    }

    // --- YPlace (search) ---

    @Test
    fun searchRowsCarryContactsAndStationIDsWhenSent(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_contacts") }
            val page = SearchManager().search("bekat")
            assertEquals(2, page.results.size)

            val plain = page.results[0]
            assertTrue("search rows name stops by tag", plain.isBusStop)
            assertNull("a search id is not a station id; there is no fallback to it", plain.stationID)
            assertEquals(emptyList<String>(), plain.phones)
            assertNull(plain.website)
            assertNull(plain.workingHours)
            assertEquals(emptyMap<String, String>(), plain.socials)
            assertNull("a full address of only the country says nothing", plain.addressLine)

            val rich = page.results[1]
            assertEquals(36979, rich.stationID)
            assertEquals(listOf("+998 67 000 00 00"), rich.phones)
            assertEquals("24/7", rich.workingHours)
            assertEquals(true, rich.openingHours?.is24x7)
            assertEquals("https://t.me/guliston_bus", rich.socials["telegram"])
            assertEquals(4.5, rich.rating)
            assertEquals(8, rich.reviewsCount)
            assertEquals("Uchrashuv ko'chasi 12, Guliston", rich.addressLine)
        }
    }

    @Test
    fun liveSearchRowsAreUnchanged(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_bank_en") }
            val page = SearchManager().search("bank")
            val first = page.results.first()
            assertEquals(291988, first.id)
            assertEquals(emptyList<String>(), first.phones)
            assertNull(first.stationID)
            assertFalse(first.isBusStop)
            assertEquals("Shodlik MFY Alisher Navoiy shoh ko'chasi 59-uy", first.addressLine)
        }
    }

    @Test
    fun placeDetailReadsTheGeoJSONFeatureShape(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_detail_feature_web") }
            val place = SearchManager().placeDetail(id = 291988)

            assertEquals("the feature id fills a missing property id", 291988, place.id)
            assertEquals("IPOTEKA-BANK", place.name)
            assertEquals("Bank filiali", place.summary)
            assertEquals("bank", place.nodeType)
            assertEquals(Coordinate(latitude = 40.496352, longitude = 68.779913), place.coordinate)
            assertEquals("Shodlik MFY Alisher Navoiy shoh ko'chasi 59-uy", place.address?.fullAddress)
            assertEquals(listOf("+998 67 225-00-00", "+998 (67) 225 11 11"), place.phones)
            assertEquals("https://ipotekabank.uz", place.website)
            assertEquals("Mo-Fr 09:00-18:00; Sa 09:00-14:00; Su off", place.workingHours)
            assertNotNull(place.openingHours)
            assertEquals(
                mapOf(
                    "telegram" to "https://t.me/ipotekabank",
                    "instagram" to "https://instagram.com/ipotekabank",
                    "whatsapp" to "https://wa.me/998901234567",
                ),
                place.socials,
            )
            assertEquals(4.6, place.rating)
            assertEquals(12, place.reviewsCount)
            assertNull(place.stationID)
        }
    }

    @Test
    fun livePlaceDetailStillDecodes(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_detail_133847") }
            val place = SearchManager().placeDetail(id = 133847)
            assertEquals("Guliston shoh 28, Guliston shahri", place.addressLine)
            assertEquals(emptyList<String>(), place.phones)
            assertNull(place.nodeType)
        }
    }

    // --- YAddress.addressLine ---

    @Test
    fun addressLineCleansAndComposes() {
        assertEquals(
            "Guliston shoh 28, Guliston shahri",
            YAddress(country = "Uzbekistan", fullAddress = "Guliston shoh 28, Guliston shahri, , , Uzbekistan").addressLine,
        )
        assertNull(YAddress(country = "Uzbekistan", fullAddress = " , , , , Uzbekistan").addressLine)
        assertEquals(
            "Amir Temur 108, Yunusobod, Toshkent",
            YAddress(street = "Amir Temur", building = "108", city = "Toshkent", district = "Yunusobod").addressLine,
        )
        assertEquals(
            "the house number is not repeated",
            "Xondamir ko'chasi 3-uy",
            YAddress(street = "Xondamir ko'chasi 3-uy", building = "3").addressLine,
        )
        assertEquals("Navoiy 59 5", YAddress(street = "Navoiy 59", building = "5").addressLine)
        assertEquals(
            "a full address no finer than the city falls back to the parts",
            "Mustaqillik, Guliston",
            YAddress(street = "Mustaqillik", city = "Guliston", country = "Uzbekistan", fullAddress = "Guliston, Uzbekistan").addressLine,
        )
        assertNull(YAddress(city = "Guliston", country = "Uzbekistan").addressLine)
        assertNull(YAddress().addressLine)
        assertEquals(
            "consecutive duplicates collapse",
            "Toshkent, Chilonzor 5",
            YAddress(fullAddress = "Toshkent, Toshkent, Chilonzor 5").addressLine,
        )
    }

    // --- PlaceContact ---

    @Test
    fun contactURLs() {
        assertEquals("tel:+998712000000", PlaceContact.phoneURL("+998 (71) 200-00-00"))
        assertEquals("tel:712000000", PlaceContact.phoneURL("71 200 00 00"))
        assertNull(PlaceContact.phoneURL("call us"))

        assertEquals("https://yarrow.uz", PlaceContact.websiteURL("yarrow.uz"))
        assertEquals("https://www.yarrow.uz/about", PlaceContact.websiteURL("www.yarrow.uz/about"))
        assertEquals("http://yarrow.uz", PlaceContact.websiteURL("http://yarrow.uz"))
        assertNull(PlaceContact.websiteURL("mailto:info@yarrow.uz"))
        assertNull(PlaceContact.websiteURL("no website"))
        assertNull(PlaceContact.websiteURL("localhost"))

        assertEquals("https://t.me/yarrow_uz", PlaceContact.socialURL(network = "Telegram", value = "@yarrow_uz"))
        assertEquals("https://t.me/yarrow_uz", PlaceContact.socialURL(network = "tg", value = "t.me/yarrow_uz"))
        assertEquals("https://wa.me/998901234567", PlaceContact.socialURL(network = "whatsApp", value = "+998 90 123-45-67"))
        assertEquals("https://facebook.com/yarrow.uz", PlaceContact.socialURL(network = "facebook", value = "yarrow.uz"))
        assertNull(PlaceContact.socialURL(network = "myspace", value = "yarrow"))
        assertNull(PlaceContact.socialURL(network = "instagram", value = "not a handle!"))
    }

    /** Android addition: a host or path outside ASCII is made a valid URL the way iOS's URL(string:) does. */
    @Test
    fun websiteURLEncodesWhatAURLCannotHold() {
        assertEquals("https://xn--e1ajmy.uz", PlaceContact.websiteURL("кофе.uz"))
        assertEquals("https://yarrow.uz/%D0%BE-%D0%BD%D0%B0%D1%81", PlaceContact.websiteURL("yarrow.uz/о-нас"))
        assertEquals("https://yarrow.uz/a%25zz?x=1#top%23two", PlaceContact.websiteURL("yarrow.uz/a%zz?x=1#top#two"))
        assertEquals("https://yarrow.uz:8080", PlaceContact.websiteURL("yarrow.uz:8080"))
    }
}
