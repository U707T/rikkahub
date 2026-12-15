package me.rerere.ai.provider.providers.openai

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.provider.ImageEditParams
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.util.json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException
import kotlin.time.Duration

/**
 * OpenRouter 没有 /images/edits，图片编辑要走图像生成接口的 input_references (#1993)
 */
class OpenAIProviderImageEditTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private var captured: Request? = null

    @Test
    fun `a failed image download never resubmits generation`() = runBlocking {
        var submissions = 0
        var downloads = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.method == "GET") {
                downloads++
                throw ConnectException("download failed")
            }
            if (++submissions == 1) throw ConnectException("connect failed")
            val data = """{"data":[{"url":"https://example.invalid/image.png"}]}"""
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(data.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val params = ImageGenerationParams(
            model = Model(modelId = "image"),
            prompt = "test",
            submitRetry = RetryPolicy.CONNECTION.copy(initialDelay = Duration.ZERO),
        )
        val error = runCatching {
            OpenAIProvider(client).generateImage(ProviderSetting.OpenAI(), params).toList()
        }.exceptionOrNull()
        assertEquals("generation attempts (${error?.javaClass?.name})", 2, submissions)
        assertEquals("download attempts", 1, downloads)
        assertTrue("expected failed download, got ${error?.javaClass?.name}", error is ConnectException)
        assertEquals("download failed", error?.message)
    }

    private val provider = OpenAIProvider(
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                captured = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"b64_json":"AAAA"}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    )

    private fun edit(baseUrl: String, size: String = "auto"): Request {
        val image = tempFolder.newFile("ref.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val items = runBlocking {
            provider.editImage(
                providerSetting = ProviderSetting.OpenAI(baseUrl = baseUrl, apiKey = "key"),
                params = ImageEditParams(
                    model = Model(modelId = "bytedance-seed/seedream-4.5"),
                    prompt = "make it watercolor",
                    images = listOf(image.absolutePath),
                    size = size,
                ),
            ).toList()
        }
        assertEquals(listOf("AAAA"), items.map { it.data })
        return captured!!
    }

    @Test
    fun `openrouter sends reference images as input_references to the generation endpoint`() {
        val request = edit("https://openrouter.ai/api/v1", size = "2048x2048")

        assertEquals("https://openrouter.ai/api/v1/images/generations", request.url.toString())
        val body = json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        assertEquals("bytedance-seed/seedream-4.5", body["model"]!!.jsonPrimitive.content)
        assertEquals("make it watercolor", body["prompt"]!!.jsonPrimitive.content)
        assertEquals("2048x2048", body["size"]!!.jsonPrimitive.content)
        val reference = body["input_references"]!!.jsonArray.single().jsonObject
        assertEquals("image_url", reference["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/png;base64,AQID",
            reference["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun `openrouter omits auto size`() {
        val request = edit("https://openrouter.ai/api/v1")

        val body = json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        assertFalse("size" in body)
    }

    @Test
    fun `other hosts keep using multipart images edits`() {
        val request = edit("https://api.openai.com/v1")

        assertEquals("https://api.openai.com/v1/images/edits", request.url.toString())
        assertTrue(request.body is MultipartBody)
    }
}
