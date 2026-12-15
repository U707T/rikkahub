package me.rerere.search

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.search.SearchServiceOptions.CustomHttpOptions
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
enum class SearchProtocol {
    Tavily, Exa, Serper;

    /** Accept a gateway origin, a provider base URL, or the complete search URL. */
    fun endpoint(baseUrl: String): HttpUrl? {
        val url = baseUrl.trim().toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
        val segments = url.encodedPathSegments.dropLastWhile { it.isEmpty() }
        val full = segments.lastOrNull() == "search"
        val prefix = if (full) segments.dropLast(1) else segments
        val known = entries.firstOrNull { it.name.equals(prefix.lastOrNull(), ignoreCase = true) }
        if (known != null && known != this) return null
        val path = when {
            full -> segments
            this == Tavily && segments == listOf("api", "tavily") -> segments
            segments.isEmpty() -> listOf(name.lowercase(), "search")
            else -> segments + "search"
        }
        return url.newBuilder().encodedPath(path.joinToString("/", prefix = "/")).build()
    }
}

object CustomHttpSearchService : SearchService<CustomHttpOptions> {
    override val name = "Custom HTTP"

    @Composable
    override fun Description() = Unit

    override fun parameters(options: CustomHttpOptions): InputSchema? = when (options.protocol) {
        SearchProtocol.Tavily -> TavilySearchService.parameters(SearchServiceOptions.TavilyOptions(id = options.id))
        SearchProtocol.Exa -> ExaSearchService.parameters(SearchServiceOptions.ExaOptions(id = options.id))
        SearchProtocol.Serper -> SerperSearchService.parameters(SearchServiceOptions.SerperOptions(id = options.id))
    }

    override fun scrapingParameters(options: CustomHttpOptions): InputSchema? = null

    override suspend fun scrape(params: JsonObject, commonOptions: SearchCommonOptions, serviceOptions: CustomHttpOptions) =
        Result.failure<ScrapedResult>(UnsupportedOperationException("Search only"))

    internal fun buildRequest(params: JsonObject, size: Int, options: CustomHttpOptions): Request {
        val endpoint = requireNotNull(options.protocol.endpoint(options.baseUrl)) { "Invalid search URL or protocol" }
        val key = options.apiKey.trim()
        require(key.isNotEmpty() && key.all { it.code in 33..126 }) { "Invalid API key" }
        val query = params["query"]?.jsonPrimitive?.contentOrNull
        require(!query.isNullOrBlank()) { "Missing search query" }
        val body = when (options.protocol) {
            SearchProtocol.Tavily -> buildJsonObject {
                put("query", query)
                put("max_results", size)
                put("topic", params["topic"]?.jsonPrimitive?.contentOrNull ?: "general")
                put("include_answer", true)
                put("include_images", true)
            }
            SearchProtocol.Exa -> ExaSearchService.buildSearchRequestBody(params, size)
            SearchProtocol.Serper -> buildJsonObject {
                put("q", query)
                put("num", size)
            }
        }
        return Request.Builder()
            .url(endpoint)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply {
                when (options.protocol) {
                    SearchProtocol.Tavily -> header("Authorization", "Bearer $key")
                    SearchProtocol.Exa, SearchProtocol.Serper -> header("X-API-KEY", key)
                }
            }.build()
    }

    override suspend fun search(
        params: JsonObject,
        commonOptions: SearchCommonOptions,
        serviceOptions: CustomHttpOptions,
    ): Result<SearchResult> = withContext(Dispatchers.IO) {
        try {
            val request = buildRequest(params, commonOptions.resultSize, serviceOptions)
            // Never forward a custom provider key to a redirected endpoint.
            val client = SearchService.httpClient.newBuilder().followRedirects(false).build()
            client.newCall(request).await().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                val raw = response.body.string()
                val result = try {
                    parseResponse(serviceOptions.protocol, raw)
                } catch (_: IllegalArgumentException) {
                    error("Invalid ${serviceOptions.protocol} search response")
                }
                Result.success(result)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    internal fun parseResponse(protocol: SearchProtocol, raw: String): SearchResult = when (protocol) {
        SearchProtocol.Tavily -> {
            val data = SearchService.json.decodeFromString<TavilySearchService.SearchResponse>(raw)
            SearchResult(
                answer = data.answer,
                items = data.results.map { SearchResult.SearchResultItem(it.title, it.url, it.content) },
                images = data.images,
            )
        }
        SearchProtocol.Exa -> ExaSearchService.mapSearchResult(SearchService.json.decodeFromString(raw))
        SearchProtocol.Serper -> {
            val payload = SearchService.json.parseToJsonElement(raw).jsonObject
            require("organic" in payload || "answerBox" in payload || "knowledgeGraph" in payload)
            val data = SearchService.json.decodeFromJsonElement(SerperSearchService.SerperSearchResponse.serializer(), payload)
            val answer = data.answerBox?.let { it.answer ?: it.snippet } ?: data.knowledgeGraph?.description
            SearchResult(
                answer = answer,
                items = data.organic.map { SearchResult.SearchResultItem(it.title, it.link, it.snippet.orEmpty()) },
            )
        }
    }
}
