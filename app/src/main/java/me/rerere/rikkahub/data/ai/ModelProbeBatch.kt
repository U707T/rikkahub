package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import java.net.SocketTimeoutException
import kotlin.uuid.Uuid

/** 列表里只保留计时和状态，不保留回复正文或异常详情。 */
internal sealed interface ModelProbeStatus {
    data object Queued : ModelProbeStatus
    data object Running : ModelProbeStatus
    data object Failed : ModelProbeStatus
    data object TimedOut : ModelProbeStatus
    data object Cancelled : ModelProbeStatus
    data class Success(val firstTokenMs: Long?, val totalMs: Long) : ModelProbeStatus
}

internal fun Result<ModelProbeResult>.toProbeStatus(): ModelProbeStatus = fold(
    onSuccess = { ModelProbeStatus.Success(it.firstTokenMs, it.totalMs) },
    onFailure = {
        when (it) {
            is ModelProbeTimeoutException, is SocketTimeoutException -> ModelProbeStatus.TimedOut
            else -> ModelProbeStatus.Failed
        }
    },
)

internal fun List<Model>.probeTargets(selected: Set<Uuid>): List<Model> =
    filter { it.id in selected && it.type == ModelType.CHAT }.distinctBy { it.id }

private const val MAX_CONCURRENT_PROBES = 3

/** 排队时间不计入单个模型的超时。状态回调沿用调用方的协程上下文。 */
internal suspend fun probeModels(
    targets: List<Model>,
    onStatus: (Uuid, ModelProbeStatus) -> Unit,
    probe: suspend (Model) -> Result<ModelProbeResult>,
) = coroutineScope {
    val slots = Semaphore(MAX_CONCURRENT_PROBES)
    targets.forEach { model ->
        launch {
            slots.withPermit {
                currentCoroutineContext().ensureActive()
                onStatus(model.id, ModelProbeStatus.Running)
                val result = try {
                    probe(model)
                } catch (e: Exception) {
                    // 单个提供商初始化失败不影响其他模型；整批取消必须继续传播。
                    currentCoroutineContext().ensureActive()
                    Result.failure(e)
                }
                currentCoroutineContext().ensureActive()
                onStatus(model.id, result.toProbeStatus())
            }
        }
    }
}
