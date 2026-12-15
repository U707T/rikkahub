package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelProbeSettings
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.HttpException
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
        var prompt: String? = null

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
        ): Flow<StreamChunk> {
            prompt = messages.last().toText()
            return attempts[calls++]()
        }

        fun callsSoFar(): Int = calls
    }

    @Test
    fun `old defaults follow global settings while custom probes keep their configuration`() {
        val global = ModelProbeSettings("global", 14)
        val oldDefault = Json.decodeFromString<Model>("""{"probe":{"prompt":"hello","timeoutSeconds":90}}""")
        val oldCustom = Json.decodeFromString<Model>("""{"probe":{"prompt":"custom","timeoutSeconds":90}}""")
        val oldTimeout = Json.decodeFromString<Model>("""{"probe":{"prompt":"hello","timeoutSeconds":2}}""")
        assertEquals(global, Json.decodeFromString<Model>("{}").effectiveProbe(global))
        assertEquals(global, oldDefault.effectiveProbe(global))
        assertEquals(ModelProbeSettings("custom", 90), oldCustom.effectiveProbe(global))
        assertEquals(ModelProbeSettings("hello", 2), oldTimeout.effectiveProbe(global))
        val independent = model.copy(useGlobalProbe = false)
        val restored = Json.decodeFromString<Model>(Json.encodeToString(independent))
        assertEquals(ModelProbeSettings(), restored.effectiveProbe(global))
    }

    @Test
    fun `following global settings preserves the last independent probe across restarts`() {
        val global = ModelProbeSettings("global", 14)
        val custom = ModelProbeSettings("custom", 25)
        assertEquals(global, model.probeForEditing(global))
        val following = model.copy(probe = custom, useGlobalProbe = true)
        val restored = Json.decodeFromString<Model>(Json.encodeToString(following))
        assertEquals(global, restored.effectiveProbe(global))
        assertEquals(custom, restored.probeForEditing(global))
        assertEquals(custom, restored.copy(useGlobalProbe = false).effectiveProbe(global))
    }

    @Test
    fun `inherited prompt and deadline apply at request time without retrying`() = runBlocking {
        val provider = FakeProvider(listOf(
            { flow { delay(2_000) } },
            { flow { emit(StreamChunk.TextDelta(id = "1", text = "ok")) } },
        ))
        val settings = ProviderSetting.OpenAI()
        val global = ModelProbeSettings("global", 1)
        val failure = probeModel(provider, settings, model, globalProbe = global).exceptionOrNull()
        assertTrue(failure is ModelProbeTimeoutException)
        assertEquals(1L, (failure as ModelProbeTimeoutException).timeout.inWholeSeconds)
        assertEquals("global", provider.prompt)
        assertEquals(1, provider.calls)
        probeModel(provider, settings, model, globalProbe = global.copy(prompt = "changed")).getOrThrow()
        assertEquals("changed", provider.prompt)
        assertEquals(2, provider.calls)
    }

    @Test
    fun `each model uses its own prompt and deadline without retrying`() = runBlocking {
        val custom = model.copy(probe = ModelProbeSettings("reply OK", 1), useGlobalProbe = false)
        val provider = FakeProvider(listOf({ flow { delay(2_000) } }))
        val global = ModelProbeSettings("global", 3)
        val failure = probeModel(provider, ProviderSetting.OpenAI(), custom, globalProbe = global).exceptionOrNull()
        assertTrue(failure is ModelProbeTimeoutException)
        assertEquals(1L, (failure as ModelProbeTimeoutException).timeout.inWholeSeconds)
        assertEquals("reply OK", provider.prompt)
        assertEquals(1, provider.calls)
        assertEquals(ModelProbeSettings(), model.probe)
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
        val result = probeModel(provider, ProviderSetting.OpenAI(), model).getOrThrow()
        assertEquals("hello", provider.prompt)
        assertEquals("hello", result.text)
        assertNotNull(result.firstTokenMs)
        // 首片之后还等了 30ms，完整回传时间必须明显大于首字时间
        assertTrue(result.totalMs - (result.firstTokenMs ?: 0) >= 20)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `network failure is returned immediately and only a new probe sends another request`() = runBlocking {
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
        val settings = ProviderSetting.OpenAI()
        val failure = probeModel(provider, settings, model)
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(1, provider.callsSoFar())
        val result = probeModel(provider, settings, model).getOrThrow()
        assertEquals(2, provider.callsSoFar())
        assertEquals("ok", result.text)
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
        val result = probeModel(provider, ProviderSetting.OpenAI(), model).getOrThrow()
        assertNull(result.firstTokenMs)
        assertEquals("", result.text)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `zero chunk stream fails instead of reporting success`() = runBlocking {
        val provider = FakeProvider(listOf({ flow<StreamChunk> { } }))
        val result = probeModel(provider, ProviderSetting.OpenAI(), model)
        assertTrue(result.exceptionOrNull() is ModelProbeEmptyResponseException)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `a synthetic finish without data is an empty response`() = runBlocking {
        val provider = FakeProvider(listOf({ flow { emit(StreamChunk.Finish(finishReason = null)) } }))
        val result = probeModel(provider, ProviderSetting.OpenAI(), model)
        assertTrue(result.exceptionOrNull() is ModelProbeEmptyResponseException)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `a transient HTTP error is reported without retrying the probe`() = runBlocking {
        val error = HttpException("HTTP 503", statusCode = 503)
        val provider = FakeProvider(listOf({ flow<StreamChunk> { throw error } }))
        val result = probeModel(provider, ProviderSetting.OpenAI(), model)
        assertEquals(error, result.exceptionOrNull())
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
        val result = probeModel(provider, ProviderSetting.OpenAI(), model)
        assertTrue(result.isFailure)
        assertEquals(1, provider.callsSoFar())
    }

    @Test
    fun `probe does not replay an interrupted stream`() = runBlocking {
        val provider = FakeProvider(
            listOf({
                flow {
                    emit(StreamChunk.TextDelta(id = "1", text = "partial"))
                    throw IOException("disconnected")
                }
            })
        )
        val result = probeModel(provider, ProviderSetting.OpenAI(), model)
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(1, provider.callsSoFar())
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
                probeModel(provider, ProviderSetting.OpenAI(), model)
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
