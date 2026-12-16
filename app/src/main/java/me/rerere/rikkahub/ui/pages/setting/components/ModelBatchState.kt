package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.ai.ModelProbeResult
import me.rerere.rikkahub.data.ai.ModelProbeStatus
import me.rerere.rikkahub.data.ai.probeModels
import me.rerere.rikkahub.data.ai.toProbeStatus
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
    private class SingleProbe(val token: Any(), val coroutineJob: Job)

    var selected by mutableStateOf(emptySet<Uuid>())
        private set
    val selecting get() = selected.isNotEmpty()
    val statuses = mutableStateMapOf<Uuid, ModelProbeStatus>()
    private val singleProbes = mutableMapOf<Uuid, SingleProbe>()
    private var singleProbeIds by mutableStateOf(emptySet<Uuid>())
    /** 正在单独测活的模型；列表项据此把测活图标切换成可取消的进行中状态。 */
    val singleProbing: Set<Uuid> get() = singleProbeIds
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
        singleProbes.keys.filterNot { it in ids }.forEach(::cancelSingle)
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
        singleProbes.keys.toList().forEach(::cancelSingle)
    }

    /**
     * 列表里的单测入口：再次点击正在进行的模型会取消它，不弹窗、不留后台请求。
     */
    fun toggleSingle(
        scope: CoroutineScope,
        model: Model,
        probe: suspend (Model) -> Result<ModelProbeResult>,
    ) {
        if (running) return
        val id = model.id
        if (id in singleProbeIds) {
            cancelSingle(id)
            return
        }
        val token = Any()
        statuses[id] = ModelProbeStatus.Running
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val status = probe(model).toProbeStatus()
                if (isCurrent(id, token)) statuses[id] = status
            } catch (e: CancellationException) {
                if (isCurrent(id, token)) statuses[id] = ModelProbeStatus.Cancelled
                throw e
            } catch (e: Exception) {
                if (isCurrent(id, token)) statuses[id] = ModelProbeStatus.Failed
            } finally {
                if (isCurrent(id, token)) {
                    singleProbes.remove(id)
                    singleProbeIds = singleProbes.keys.toSet()
                }
            }
        }
        singleProbes[id] = SingleProbe(token, job)
        singleProbeIds = singleProbes.keys.toSet()
        job.start()
    }

    fun cancelSingle(id: Uuid) {
        val probe = singleProbes.remove(id) ?: return
        singleProbeIds = singleProbes.keys.toSet()
        statuses[id] = ModelProbeStatus.Cancelled
        probe.coroutineJob.cancel()
    }

    private fun isCurrent(id: Uuid, token: Any): Boolean = singleProbes[id]?.token === token

    fun start(
        scope: CoroutineScope,
        targets: List<Model>,
        probe: suspend (Model) -> Result<ModelProbeResult>,
    ) {
        if (running || targets.isEmpty()) return
        singleProbes.keys.toList().forEach(::cancelSingle)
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
