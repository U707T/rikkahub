package me.rerere.search

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.search.SearchServiceOptions.CustomHttpOptions
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomHttpSearchServiceTest {
    private val root = "https://example.test"
    private val options = CustomHttpOptions(baseUrl = root, apiKey = "test-only")
    private val params = buildJsonObject { put("query", "test query") }

    @Test
    fun `provider bases and complete search paths resolve once`() {
        for (protocol in SearchProtocol.entries) {
            val base = "$root/${protocol.name.lowercase()}"
            for (address in listOf(root, "$root/", base, "$base/", "$base/search", "$base/search/")) {
                assertEquals("$base/search", protocol.endpoint(address).toString())
            }
            assertEquals("$root/api/v1/search", protocol.endpoint("$root/api/v1/").toString())
        }
        assertEquals("$root/api/tavily", SearchProtocol.Tavily.endpoint("$root/api/tavily").toString())
        assertNull(SearchProtocol.Exa.endpoint("$root/serper/search"))
        assertNull(SearchProtocol.Tavily.endpoint(""))
        assertNull(SearchProtocol.Exa.endpoint("$root/exa?debug=true"))
        assertNull(SearchProtocol.Exa.endpoint("$root/exa#search"))
    }

    @Test
    fun `post body and authentication follow the selected upstream protocol`() {
        for (protocol in SearchProtocol.entries) {
            val request = CustomHttpSearchService.buildRequest(params, 6, options.copy(protocol = protocol))
            val body = requireNotNull(request.body)
            val buffer = Buffer()
            body.writeTo(buffer)
            val raw = buffer.readUtf8()
            val json = Json.parseToJsonElement(raw).jsonObject
            assertEquals("POST", request.method)
            assertEquals("json", body.contentType()?.subtype)
            assertFalse(raw.contains(options.apiKey))
            assertFalse(request.url.toString().contains(options.apiKey))
            assertEquals(if (protocol == SearchProtocol.Tavily) "Bearer test-only" else null, request.header("Authorization"))
            assertEquals(if (protocol == SearchProtocol.Tavily) null else "test-only", request.header("X-API-Key"))
            val queryKey = if (protocol == SearchProtocol.Serper) "q" else "query"
            val countKey = when (protocol) {
                SearchProtocol.Tavily -> "max_results"
                SearchProtocol.Exa -> "numResults"
                SearchProtocol.Serper -> "num"
            }
            assertEquals("test query", json.getValue(queryKey).jsonPrimitive.content)
            assertEquals("6", json.getValue(countKey).jsonPrimitive.content)
        }
    }

    @Test
    fun `settings round trip and expose search only`() {
        val value = options.copy(name = "Gateway", protocol = SearchProtocol.Exa)
        val raw = Json.encodeToString<SearchServiceOptions>(value)
        assertEquals(value, Json.decodeFromString<SearchServiceOptions>(raw))
        assertEquals("Gateway", value.displayName)
        assertFalse(value.toString().contains(value.apiKey))
        assertSame(CustomHttpSearchService, SearchService.getService(value))
        assertNotNull(CustomHttpSearchService.parameters(value))
        assertNull(CustomHttpSearchService.scrapingParameters(value))
        assertTrue(SearchServiceOptions.FACTORIES.getValue(CustomHttpOptions::class)() is CustomHttpOptions)
    }

    @Test
    fun `gateway responses map into search results`() {
        val fixtures = mapOf(
            SearchProtocol.Tavily to """{"results":[{"title":"Title","url":"$root","content":"Text"}]}""",
            SearchProtocol.Exa to """{"results":[{"id":"1","title":"Title","url":"$root","text":"Text"}]}""",
            SearchProtocol.Serper to """{"organic":[{"title":"Title","link":"$root","snippet":"Text"}]}""",
        )
        for ((protocol, raw) in fixtures) {
            val result = CustomHttpSearchService.parseResponse(protocol, raw)
            assertEquals(SearchResult.SearchResultItem("Title", root, "Text"), result.items.single())
        }
    }

    @Test
    fun `a Serper error object is not a successful empty search`() {
        val bad = runCatching { CustomHttpSearchService.parseResponse(SearchProtocol.Serper, """{"error":"failed"}""") }
        assertTrue(bad.isFailure)
        val empty = CustomHttpSearchService.parseResponse(SearchProtocol.Serper, """{"organic":[]}""")
        assertTrue(empty.items.isEmpty())
    }

    @Test
    fun `invalid settings send nothing and gateway failures do not echo the body`() = runBlocking {
        val original = SearchService.httpClient
        var requests = 0
        SearchService.httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(401).message("Unauthorized").body("private body".toResponseBody()).build()
        }.build()
        try {
            val common = SearchCommonOptions()
            for (invalid in listOf(options.copy(apiKey = ""), options.copy(baseUrl = ""))) {
                assertTrue(CustomHttpSearchService.search(params, common, invalid).isFailure)
            }
            assertEquals(0, requests)
            val failure = CustomHttpSearchService.search(params, common, options).exceptionOrNull()
            assertEquals("HTTP 401", failure?.message)
            assertEquals(1, requests)
        } finally {
            SearchService.httpClient = original
        }
    }
}
