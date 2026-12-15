package me.rerere.ai.provider.providers.openai

import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessagePart
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.util.json
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatCompletionsStreamDecoderNullTest {
    @Test
    fun `explicit null fields from compatible relays do not break decoding`() {
        val decoder = ChatCompletionsStreamDecoder()
        val lines = listOf(
            """{"id":"r1","choices":[{"index":0,"delta":{"content":null,"reasoning_content":"We"},"finish_reason":null}],"usage":null}""",
            "null",
            """{"id":"r1","choices":[{"index":0,"delta":{"content":null,"reasoning_content":" need","reasoning_details":[null]},"finish_reason":null}],"usage":null}""",
            """{"id":"r1","choices":[{"index":0,"delta":{"content":"Hi","annotations":[null,{"type":"url_citation","url_citation":null}]},"finish_reason":null}],"usage":null}""",
        )
        val chunks = lines.flatMap { decoder.accept(SseEvent(data = it)).chunks }

        assertEquals(
            "We need",
            chunks.filterIsInstance<StreamChunk.ReasoningDelta>().joinToString("") { it.text },
        )
        assertEquals("Hi", chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text })
        assertEquals(1, chunks.filterIsInstance<StreamChunk.Annotations>().single().annotations.size)
    }

    @Test
    fun `refusal and unknown annotation do not abort stream`() {
        val decoder = ChatCompletionsStreamDecoder()
        val chunks = decoder.accept(SseEvent(
            data = json.encodeToString(buildJsonObject {
                put("id", "r1")
                put("choices", buildJsonArray {
                    add(buildJsonObject {
                        put("index", 0)
                        put("delta", buildJsonObject {
                            put("refusal", "not allowed")
                            put("annotations", buildJsonArray {
                                add(buildJsonObject { put("type", "future_annotation") })
                            })
                        })
                    })
                })
            }),
        )).chunks

        assertEquals("not allowed", chunks.filterIsInstance<StreamChunk.TextDelta>().joinToString("") { it.text })
    }

    @Test
    fun `non png data images keep their payload and mime type`() {
        val decoder = ChatCompletionsStreamDecoder()
        val chunks = decoder.accept(SseEvent(
            data = json.encodeToString(buildJsonObject {
                put("id", "r1")
                put("choices", buildJsonArray {
                    add(buildJsonObject {
                        put("index", 0)
                        put("delta", buildJsonObject {
                            put("images", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject {
                                        put("url", "data:image/webp;base64,AAAA")
                                    })
                                })
                            })
                        })
                    })
                })
            }),
        )).chunks

        val start = chunks.filterIsInstance<StreamChunk.ImageStart>().single()
        assertEquals("image/webp", start.mimeType)
        assertEquals("AAAA", chunks.filterIsInstance<StreamChunk.ImageDelta>().single().data)
    }
}
