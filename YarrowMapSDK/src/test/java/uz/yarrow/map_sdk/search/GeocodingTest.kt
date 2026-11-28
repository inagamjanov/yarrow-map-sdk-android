// GeocodingManager against a stub host: the reverse request each fallback policy sends, both
// hosts' response shapes, and forward geocoding on top of search. The iOS suite has no geocoding
// cases; these pin the Android GeocodeDTO decoder to the iOS rules (field precedence, wrong-typed
// values read as absent, an envelope without data is an empty address).

package uz.yarrow.map_sdk.search

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.service.GeocodingManager

class GeocodingTest {

    private val guliston = Coordinate(latitude = 40.4995, longitude = 68.7813)

    @Test
    fun reverseUsesTheGISHostByDefault(): Unit = runBlocking {
        CoreStub(fallback = YarrowMaps.FallbackPolicy.AUTOMATIC).use { stub ->
            stub.handler = {
                json("""{"success":true,"message":"","data":{"street_address":"Navoiy ko'chasi","area":"Guliston","district":"Guliston shahri","region":"Sirdaryo viloyati"}}""")
            }
            val address = GeocodingManager().reverse(guliston)

            val request = stub.requests.single()
            assertEquals("POST", request.method)
            assertEquals("/gis/api/geocoding/", request.urlPath)
            assertNull("the GIS geocoder takes no key", request.query("api_key"))
            assertEquals("""{"lat":"40.4995","lng":"68.7813"}""", request.body.readUtf8())
            assertEquals(
                YAddress(street = "Navoiy ko'chasi", city = "Guliston", district = "Guliston shahri", region = "Sirdaryo viloyati"),
                address,
            )
        }
    }

    @Test
    fun reverseUnderGatewayOnlyReadsTheGatewayShape(): Unit = runBlocking {
        CoreStub(fallback = YarrowMaps.FallbackPolicy.GATEWAY_ONLY).use { stub ->
            stub.handler = {
                json(
                    """{"city":"Guliston","area":"ignored","country":"Uzbekistan","street":"Navoiy","street_address":"ignored",
                       "building":5,"full_address":"ignored","fullAddress":"Navoiy 5, Guliston","location":{"lat":40.5,"lng":68.78}}"""
                )
            }
            val address = GeocodingManager().reverse(guliston)

            val request = stub.requests.single()
            assertEquals("GET", request.method)
            assertEquals("/api/geocoding/address", request.urlPath)
            assertEquals("40.4995", request.query("latitude"))
            assertEquals("68.7813", request.query("longitude"))
            assertEquals("test-key", request.query("api_key"))
            assertEquals("Guliston", address.city)
            assertEquals("Navoiy", address.street)
            assertNull("a wrong-typed value reads as absent", address.building)
            assertEquals("Navoiy 5, Guliston", address.fullAddress)
            assertEquals(Coordinate(40.5, 68.78), address.coordinate)
        }
    }

    @Test
    fun anEnvelopeWithoutDataIsAnEmptyAddress(): Unit = runBlocking {
        CoreStub(fallback = YarrowMaps.FallbackPolicy.AUTOMATIC).use { stub ->
            stub.handler = { json("""{"success":true,"message":"","data":null}""") }
            assertEquals(YAddress(), GeocodingManager().reverse(guliston))
        }
    }

    @Test
    fun forwardReturnsTheMatchingPlacesAddresses(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_bank_en") }
            val addresses = GeocodingManager().forward("bank", near = guliston, limit = 15)
            assertEquals("15", stub.requests.single().query("page_size"))
            assertEquals(15, addresses.size)
            assertEquals("Shodlik MFY Alisher Navoiy shoh ko'chasi 59-uy", addresses.first().street)
        }
    }
}
