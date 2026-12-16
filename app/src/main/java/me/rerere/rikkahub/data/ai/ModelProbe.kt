package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelProbeSettings
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** 单模型测活结果：首字延迟、完整回传耗时和流式文本 */
data class ModelProbeResult(
    val firstTokenMs: Long?,
    val totalMs: Long,
    val text: String,
)

/** 测活整体超时：模型长时间没有响应时给出明确失败，而不是一直转圈 */
class ModelProbeTimeoutException(val timeout: Duration) :
    Exception("model probe timed out after ${timeout.inWholeSeconds}s")

/** 即使 HTTP 状态正常，也不能把没有任何分片的空流当成测活成功。 */
class ModelProbeEmptyResponseException : Exception("model probe received no stream chunks")

/**
 * 只测一次，不应用全局重试策略，以免掩盖失败或者扭曲延迟。
 *
 * 首字按第一个有内容的分片（文本、思考或工具调用）计算；流结束前没有内容时首字为 null。
 *
 * 调用方主动取消（再次点击测活图标、退出页面）时按取消继续抛出；只有 [timeout] 到点时才转成
 * [ModelProbeTimeoutException] 失败结果。
 */
suspend fun probeModel(
    provider: Provider<ProviderSetting>,
    providerSetting: ProviderSetting,
    model: Model,
    timeout: Duration? = null,
    globalProbe: ModelProbeSettings = ModelProbeSettings(),
): Result<ModelProbeResult> {
    val probe = model.effectiveProbe(globalProbe)
    val deadline = timeout ?: probe.timeoutSeconds.coerceIn(ModelProbeSettings.TIMEOUT_RANGE).seconds
    return try {
        val result = withTimeoutOrNull(deadline) {
            collectProbe(provider, providerSetting, model, probe.prompt)
        } ?: return Result.failure(ModelProbeTimeoutException(deadline))
        Result.success(result)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        currentCoroutineContext().ensureActive()
        Result.failure(error)
    }
}

private suspend fun modelProbeStream(
    provider: Provider<ProviderSetting>,
    providerSetting: ProviderSetting,
    model: Model,
    prompt: String,
): Flow<StreamChunk> = provider.streamText(
    providerSetting = providerSetting,
    messages = listOf(
        UIMessage.system("You are a helpful assistant."),
        UIMessage.user(prompt.ifBlank { ModelProbeSettings().prompt }),
    ),
    params = TextGenerationParams(
        model = model,
        customHeaders = model.customHeaders,
        customBody = model.customBodies,
        reasoningLevel = ReasoningLevel.AUTO,
    ),
)

private suspend fun collectProbe(
    provider: Provider<ProviderSetting>,
    providerSetting: ProviderSetting,
    model: Model,
    prompt: String,
): ModelProbeResult {
    val started = TimeSource.Monotonic.markNow()
    var firstTokenMs: Long? = null
    var receivedChunk = false
    val text = StringBuilder()
    modelProbeStream(provider, providerSetting, model, prompt).collect { chunk ->
        currentCoroutineContext().ensureActive()
        // 解码器在空连接关闭时也可能补一个 Finish。
        if (chunk !is StreamChunk.Finish) receivedChunk = true
        val piece = chunk.textPiece()
        if (piece != null && piece.isNotEmpty()) {
            if (firstTokenMs == null) {
                firstTokenMs = started.elapsedNow().inWholeMilliseconds
            }
            text.append(piece)
        }
    }
    if (!receivedChunk) throw ModelProbeEmptyResponseException()
    return ModelProbeResult(
        firstTokenMs = firstTokenMs,
        totalMs = started.elapsedNow().inWholeMilliseconds,
        text = text.toString(),
    )
}

private fun StreamChunk.textPiece(): String? = when (this) {
    is StreamChunk.TextDelta -> text
    is StreamChunk.ReasoningDelta -> text
    is StreamChunk.ToolCallDelta -> toolNameDelta + inputDelta
    else -> null
}
