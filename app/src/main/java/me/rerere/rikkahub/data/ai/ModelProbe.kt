package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.flow.Flow
import me.rerere.ai.agent.RetryAttempt
import me.rerere.ai.agent.RetryPolicy
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.rerere.ai.agent.withRetry
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import kotlin.time.TimeSource

/** 单模型测活结果：首字延迟、完整回传耗时、流式文本和重试次数 */
data class ModelProbeResult(
    val firstTokenMs: Long?,
    val totalMs: Long,
    val text: String,
    val retries: Int,
)

/**
 * 对单个模型做一次流式测活：统计首字时间和完整回传时间，失败时按 [retryPolicy] 自动重试。
 *
 * 首字按第一个有内容的分片（文本、思考或工具调用）计算；流结束前没有内容时首字为 null。
 * 每次重试都从新的请求开始计时和累计文本。
 */
suspend fun probeModel(
    provider: Provider<ProviderSetting>,
    providerSetting: ProviderSetting,
    model: Model,
    retryPolicy: RetryPolicy = RetryPolicy.NETWORK,
    onRetry: suspend (RetryAttempt) -> Unit = {},
): Result<ModelProbeResult> = runCatching {
    var retryCount = 0
    val result = withRetry(
        policy = retryPolicy,
        onRetry = { attempt ->
            retryCount = attempt.retry
            onRetry(attempt)
        },
    ) {
        collectProbe(provider, providerSetting, model)
    }
    result.copy(retries = retryCount)
}

suspend fun modelProbeStream(
    provider: Provider<ProviderSetting>,
    providerSetting: ProviderSetting,
    model: Model,
): Flow<StreamChunk> = provider.streamText(
    providerSetting = providerSetting,
    messages = listOf(
        UIMessage.system("You are a helpful assistant."),
        UIMessage.user("hello"),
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
): ModelProbeResult {
    val started = TimeSource.Monotonic.markNow()
    var firstTokenMs: Long? = null
    val text = StringBuilder()
    modelProbeStream(provider, providerSetting, model).collect { chunk ->
        currentCoroutineContext().ensureActive()
        val piece = chunk.textPiece()
        if (piece != null && piece.isNotEmpty()) {
            if (firstTokenMs == null) {
                firstTokenMs = started.elapsedNow().inWholeMilliseconds
            }
            text.append(piece)
        }
    }
    return ModelProbeResult(
        firstTokenMs = firstTokenMs,
        totalMs = started.elapsedNow().inWholeMilliseconds,
        text = text.toString(),
        retries = 0,
    )
}

private fun StreamChunk.textPiece(): String? = when (this) {
    is StreamChunk.TextDelta -> text
    is StreamChunk.ReasoningDelta -> text
    is StreamChunk.ToolCallDelta -> toolNameDelta + inputDelta
    else -> null
}
