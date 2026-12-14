package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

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
                        delay(30)
                        emit(StreamChunk.TextDelta(id = "1", text = "lo"))
                    }
                }
            )
        )
        val result = probeModel(provider, ProviderSetting.OpenAI(), model, RetryPolicy.NONE).getOrThrow()
        assertEquals("hello", result.text)
        assertNotNull(result.firstTokenMs)
        // 首片之后还等了 30ms，完整回传时间必须明显大于首字时间
        assertTrue(result.totalMs - (result.firstTokenMs ?: 0) >= 20)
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
        val result = probeModel(
            provider = provider,
            providerSetting = ProviderSetting.OpenAI(),
            model = model,
            retryPolicy = RetryPolicy(maxRetries = 2, initialDelay = 1.milliseconds),
        ).getOrThrow()
        assertEquals(2, provider.callsSoFar())
        assertEquals("ok", result.text)
        assertEquals(1, result.retries)
    }

    @Test
    fun `stream without content still succeeds and reports no first token`() = runBlocking {
        val provider = FakeProvider(
            listOf(
                {
                    flow<StreamChunk> {
                        emit(StreamChunk.TextEnd(id = "1"))
                    }
                }
            )
        )
        val result = probeModel(provider, ProviderSetting.OpenAI(), model, RetryPolicy.NONE).getOrThrow()
        assertNull(result.firstTokenMs)
        assertEquals("", result.text)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `zero chunk stream fails instead of reporting success`() = runBlocking {
        // 网关返回 4xx/5xx 错误页时 provider 会直接 close(null)：流正常结束但一个分片都没有
        val provider = FakeProvider(listOf({ flow<StreamChunk> { } }))
        val result = probeModel(provider, ProviderSetting.OpenAI(), model, RetryPolicy(maxRetries = 3))
        assertTrue(result.exceptionOrNull() is ModelProbeEmptyResponseException)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `probe does not retry non network failures`() = runBlocking {
        val provider = FakeProvider(
            listOf(
                { flow<StreamChunk> { throw IllegalStateException("bad request") } },
                { flow { emit(StreamChunk.TextDelta(id = "1", text = "should not run")) } },
            )
        )
        val result = probeModel(provider, ProviderSetting.OpenAI(), model, RetryPolicy(maxRetries = 3))
        assertTrue(result.isFailure)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `probe gives up after max retries`() = runBlocking {
        val attempts = List(3) {
            {
                flow<StreamChunk> { throw IOException("boom") }
            }
        }
        val provider = FakeProvider(attempts)
        val result = probeModel(
            provider = provider,
            providerSetting = ProviderSetting.OpenAI(),
            model = model,
            retryPolicy = RetryPolicy(maxRetries = 2, initialDelay = 1.milliseconds),
        )
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(3, provider.callsSoFar())
    }

    @Test
    fun `probe times out when the model never responds`() = runBlocking {
        val provider = FakeProvider(
            listOf(
                {
                    flow<StreamChunk> {
                        delay(30_000)
                    }
                }
            )
        )
        val result = probeModel(
            provider = provider,
            providerSetting = ProviderSetting.OpenAI(),
            model = model,
            retryPolicy = RetryPolicy.NONE,
            timeout = 100.milliseconds,
        )
        assertTrue(result.exceptionOrNull() is ModelProbeTimeoutException)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `cancellation is propagated instead of becoming a failure`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val provider = FakeProvider(
            listOf(
                {
                    flow<StreamChunk> {
                        started.complete(Unit)
                        delay(30_000)
                    }
                }
            )
        )
        var returnedNormally = false
        val job = launch {
            try {
                probeModel(provider, ProviderSetting.OpenAI(), model, RetryPolicy.NONE)
                returnedNormally = true
            } catch (_: CancellationException) {
                // 预期：调用方取消时继续抛出，不转成失败结果
            }
        }
        started.await()
        job.cancelAndJoin()
        assertFalse("cancelled probe must not return a result", returnedNormally)
    }
}
