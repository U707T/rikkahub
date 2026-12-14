package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ModelProbeTest {
    private val model = Model(modelId = "test-model", displayName = "Test Model")

    private class FakeProvider(
        private val attempts: List<() -> Flow<StreamChunk>>,
    ) : Provider<ProviderSetting> {
        var calls = 0

        override suspend fun listModels(providerSetting: ProviderSetting): List<Model> = emptyList()

        override suspend fun generateText(
            providerSetting: ProviderSetting,
            messages: List<UIMessage>,
            params: TextGenerationParams,
        ): TextGenerationResult = error("not used")

        override suspend fun streamText(
            providerSetting: ProviderSetting,
            messages: List<UIMessage>,
            params: TextGenerationParams,
        ): Flow<StreamChunk> = attempts[calls++]()

        fun callsSoFar(): Int = calls
    }

    @Test
    fun `probe result includes first token and total time`() = runBlocking {
        val provider = FakeProvider(
            listOf(
                {
                    flow {
                        emit(StreamChunk.TextDelta(id = "1", text = "hel"))
                        emit(StreamChunk.TextDelta(id = "1", text = "lo"))
                    }
                }
            )
        )
        val result = probeModel(provider, ProviderSetting.OpenAI(), model, RetryPolicy.NONE).getOrThrow()
        assertEquals("hello", result.text)
        assertTrue((result.firstTokenMs ?: -1) >= 0)
        assertTrue(result.totalMs >= (result.firstTokenMs ?: 0))
        assertEquals(0, result.retries)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `probe retries network failures`() = runBlocking {
        val provider = FakeProvider(
            listOf(
                { flow { throw IOException("boom") } },
                {
                    flow {
                        emit(StreamChunk.TextDelta(id = "1", text = "ok"))
                    }
                }
            )
        )
        val result = probeModel(provider, ProviderSetting.OpenAI(), model, RetryPolicy(maxRetries = 2)).getOrThrow()
        assertEquals(2, provider.callsSoFar())
        assertEquals("ok", result.text)
        assertEquals(1, result.retries)
    }
}
