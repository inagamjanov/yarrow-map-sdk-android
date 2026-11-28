// "Did you mean ..." suggestions on a search page. The Yarrow web app reads `didYouMean` as an
// array of strings; no live response has carried one yet, so the decoder is tolerant: any
// spelling of the key (`did_you_mean`, `suggestions`), a single string or a list, `{"text": ...}`
// entries and Elasticsearch phrase-suggester entries, and it never takes a place row for a
// suggestion. Port of the iOS SearchDidYouMeanTests.

package uz.yarrow.map_sdk.search

import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.model.YSearchPage
import uz.yarrow.map_sdk.model.dto.SearchPageDTO
import uz.yarrow.map_sdk.service.SearchManager

class SearchDidYouMeanTest {

    private fun page(json: String, query: String? = null): YSearchPage =
        Gson().fromJson(json, SearchPageDTO::class.java).mapped(query = query)

    // --- Shapes ---

    @Test
    fun webAppShapeIsAnArrayOfStrings() {
        val result = page("""{"page":1,"pageSize":15,"didYouMean":["аптека","аптеки"]}""")
        assertEquals(listOf("аптека", "аптеки"), result.didYouMean)
        assertTrue(result.results.isEmpty())
    }

    @Test
    fun anySpellingOfTheKeyAndASingleString() {
        assertEquals(listOf("bank"), page("""{"did_you_mean":"bank"}""").didYouMean)
        assertEquals(listOf("bank"), page("""{"DidYouMean":["bank"]}""").didYouMean)
        assertEquals(listOf("apteka"), page("""{"suggestions":["apteka"]}""").didYouMean)
        assertEquals(listOf("apteka"), page("""{"suggestion":"apteka"}""").didYouMean)
        // `didYouMean` wins over `suggestions` when both are there.
        assertEquals(listOf("a"), page("""{"suggestions":["b"],"didYouMean":["a"]}""").didYouMean)
    }

    @Test
    fun entriesAreTrimmedDedupedAndJunkIsSkipped() {
        val result = page(
            """
            {"didYouMean":["a"," a ","A","","  ",null,5,true,"null",{"text":"b"},{"query":"c"},
                           {"id":1,"name":"A place"},["d"]]}
            """
        )
        assertEquals(listOf("a", "b", "c", "d"), result.didYouMean)
    }

    @Test
    fun phraseSuggesterEntriesYieldTheirOptions() {
        val result = page(
            """
            {"didYouMean":[{"text":"aptka","offset":0,"length":5,
                            "options":[{"text":"apteka","score":0.9},{"text":"aptek","score":0.4}]}]}
            """
        )
        assertEquals("the entry's own text is the query as typed", listOf("apteka", "aptek"), result.didYouMean)
    }

    @Test
    fun placeRowsUnderSuggestionsAreNotSpellingSuggestions() {
        val result = page("""{"suggestions":[{"id":7,"name":"Chorsu"},{"id":8,"name":"Chilonzor"}]}""")
        assertEquals(emptyList<String>(), result.didYouMean)
    }

    @Test
    fun absentOrUnusableIsEmpty() {
        assertEquals(emptyList<String>(), page("""{"page":1,"pageSize":15,"aggregations":{}}""").didYouMean)
        assertEquals(emptyList<String>(), page("""{"didYouMean":null}""").didYouMean)
        assertEquals(emptyList<String>(), page("""{"didYouMean":{}}""").didYouMean)
        assertEquals(emptyList<String>(), page("""{"didYouMean":[]}""").didYouMean)
        assertEquals(
            emptyList<String>(),
            YSearchPage(total = 0, page = 1, pageSize = 0, results = emptyList(), aggregations = null).didYouMean,
        )
    }

    @Test
    fun aSuggestionThatRepeatsTheQueryIsDropped() {
        val result = page("""{"didYouMean":["Aptka ","apteka"]}""", query = " aptka")
        assertEquals(listOf("apteka"), result.didYouMean)
    }

    // --- Through SearchManager ---

    @Test
    fun liveResultPagesHaveNoSuggestions(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_bank_en") }
            val page = SearchManager().search("bank")
            assertEquals(15, page.results.size)
            assertEquals(emptyList<String>(), page.didYouMean)
        }
    }

    @Test
    fun searchReturnsTheSuggestionsOfAnEmptyPage(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { json("""{"page":1,"pageSize":15,"aggregations":{},"didYouMean":["apteka","APTKA","Aptekalar"]}""") }
            val page = SearchManager().search("aptka")
            assertEquals(0, page.total)
            assertEquals(listOf("apteka", "Aptekalar"), page.didYouMean)
        }
    }
}
