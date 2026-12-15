package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.ai.ModelProbeResult
import me.rerere.rikkahub.data.ai.ModelProbeStatus
import me.rerere.rikkahub.data.ai.probeModels
import java.util.Locale
import kotlin.uuid.Uuid

internal fun Long?.probeSeconds(): String = if (this == null) "–" else String.format(Locale.ROOT, "%.2fs", this / 1000.0)

// 色条取两项中较慢的等级。
internal enum class ProbeSpeed { FAST, MODERATE, SLOW, UNKNOWN }

internal fun Long?.probeSpeed(fast: Long, moderate: Long): ProbeSpeed = when {
    this == null -> ProbeSpeed.UNKNOWN
    this <= fast -> ProbeSpeed.FAST
    this <= moderate -> ProbeSpeed.MODERATE
    else -> ProbeSpeed.SLOW
}

/** 取较慢的一项；缺少首字时用完整耗时决定色条，不能把未知当成最慢。 */
internal fun ProbeSpeed.slowest(other: ProbeSpeed): ProbeSpeed = when {
    this == ProbeSpeed.UNKNOWN -> other
    other == ProbeSpeed.UNKNOWN -> this
    ordinal >= other.ordinal -> this
    else -> other
}

internal fun ProviderSetting.withoutModels(ids: Set<Uuid>): ProviderSetting =
    copyProvider(models = models.filterNot { it.id in ids })

/** 归属提供商详情页，不随列表项滚出屏幕丢失，也不在进程恢复时重放请求。 */
internal class ModelBatchState {
    var selected by mutableStateOf(emptySet<Uuid>())
        private set
    val selecting get() = selected.isNotEmpty()
    val statuses = mutableStateMapOf<Uuid, ModelProbeStatus>()
    var running by mutableStateOf(false)
        private set
    var completed by mutableIntStateOf(0)
        private set
    private var job: Job? = null

    fun toggle(id: Uuid) {
        if (!running) selected = if (id in selected) selected - id else selected + id
    }

    fun toggleAll(models: List<Model>) {
        if (running) return
        selected = if (selected.size == models.size) emptySet() else models.mapTo(mutableSetOf()) { it.id }
    }

    fun reconcile(models: List<Model>) {
        val ids = models.mapTo(mutableSetOf()) { it.id }
        if (!ids.containsAll(selected)) {
            stop()
            selected = selected.intersect(ids)
        }
        statuses.keys.retainAll(ids)
    }

    fun exit() {
        stop()
        selected = emptySet()
    }

    fun stop() {
        job?.cancel()
    }

    fun start(
        scope: CoroutineScope,
        targets: List<Model>,
        probe: suspend (Model) -> Result<ModelProbeResult>,
    ) {
        if (running || targets.isEmpty()) return
        running = true
        completed = 0
        targets.forEach { statuses[it.id] = ModelProbeStatus.Queued }
        // 先进入 try，确保即使立刻停止也会清理所有排队项。
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                probeModels(targets, onStatus = { id, status ->
                    statuses[id] = status
                    if (status != ModelProbeStatus.Running) completed++
                }, probe = probe)
            } finally {
                targets.forEach { model ->
                    when (statuses[model.id]) {
                        ModelProbeStatus.Running, ModelProbeStatus.Queued -> statuses[model.id] = ModelProbeStatus.Cancelled
                        else -> Unit
                    }
                }
                running = false
            }
        }
    }
}
