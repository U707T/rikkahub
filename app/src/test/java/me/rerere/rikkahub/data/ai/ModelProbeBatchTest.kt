package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.ui.pages.setting.components.ModelBatchState
import me.rerere.rikkahub.ui.pages.setting.components.ProbeSpeed
import me.rerere.rikkahub.ui.pages.setting.components.probeSeconds
import me.rerere.rikkahub.ui.pages.setting.components.probeSpeed
import me.rerere.rikkahub.ui.pages.setting.components.slowest
import me.rerere.rikkahub.ui.pages.setting.components.withoutModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

class ModelProbeBatchTest {
    private val models = List(7) { Model(modelId = "m$it", displayName = "same name") }
    private val ok = Result.success(ModelProbeResult(621, 2380, "preview only"))

    @Test
    fun `inline times use two decimal seconds and never invent a missing first token`() {
        assertEquals("0.62s", 621L.probeSeconds())
        assertEquals("2.38s", 2380L.probeSeconds())
        assertEquals("1.00s", 999L.probeSeconds())
        assertEquals("0.00s", 0L.probeSeconds())
        assertEquals("600.00s", 600000L.probeSeconds())
        assertEquals("–", null.probeSeconds())
    }

    @Test
    fun `first and total have independent inclusive speed thresholds`() {
        assertEquals(ProbeSpeed.UNKNOWN, null.probeSpeed(1000, 3000))
        assertEquals(ProbeSpeed.FAST, 1000L.probeSpeed(1000, 3000))
        assertEquals(ProbeSpeed.MODERATE, 3000L.probeSpeed(1000, 3000))
        assertEquals(ProbeSpeed.FAST, 3000L.probeSpeed(3000, 10000))
        assertEquals(ProbeSpeed.MODERATE, 10000L.probeSpeed(3000, 10000))
        assertEquals(ProbeSpeed.SLOW, 10001L.probeSpeed(3000, 10000))
    }

    @Test
    fun `color bar ignores an unknown first token and follows the slower known speed`() {
        assertEquals(ProbeSpeed.FAST, ProbeSpeed.UNKNOWN.slowest(ProbeSpeed.FAST))
        assertEquals(ProbeSpeed.SLOW, ProbeSpeed.FAST.slowest(ProbeSpeed.SLOW))
        assertEquals(ProbeSpeed.SLOW, ProbeSpeed.SLOW.slowest(ProbeSpeed.MODERATE))
        assertEquals(ProbeSpeed.MODERATE, ProbeSpeed.MODERATE.slowest(ProbeSpeed.UNKNOWN))
        assertEquals(ProbeSpeed.UNKNOWN, ProbeSpeed.UNKNOWN.slowest(ProbeSpeed.UNKNOWN))
    }

    @Test
    fun `only unique selected chat models qualify and order follows the list`() {
        val mixed = listOf(
            models[0], models[1].copy(type = ModelType.IMAGE), models[2].copy(type = ModelType.EMBEDDING),
            models[3], models[4], models[3],
        )
        val selected = mixed.map { it.id }.toSet() - models[0].id
        assertEquals(listOf(models[3], models[4]), mixed.probeTargets(selected))
        assertTrue(mixed.probeTargets(setOf(models[1].id, models[2].id)).isEmpty())
    }

    @Test
    fun `batch removal preserves other models and their results even with identical names`() {
        val batch = ModelBatchState()
        batch.toggle(models[1].id)
        batch.toggle(models[3].id)
        models.forEach { batch.statuses[it.id] = ok.toProbeStatus() }
        val latest = ProviderSetting.OpenAI(models = models.reversed() + Model(modelId = "added"))
        val updated = latest.withoutModels(batch.selected)
        batch.reconcile(updated.models)
        assertEquals(listOf("m6", "m5", "m4", "m2", "m0", "added"), updated.models.map { it.modelId })
        assertEquals(latest.id, updated.id)
        assertFalse(batch.selecting)
        assertEquals(updated.models.dropLast(1).map { it.id }.toSet(), batch.statuses.keys.toSet())
    }

    @Test
    fun `failures are isolated and timings stay with their model`() = runBlocking {
        val statuses = mutableMapOf<Uuid, ModelProbeStatus>()
        probeModels(models, { id, status -> statuses[id] = status }) { model ->
            when (model) {
                models[0] -> error("provider unavailable")
                models[1] -> Result.failure(ModelProbeTimeoutException(1.seconds))
                models[2] -> Result.failure(ModelProbeEmptyResponseException())
                models[3] -> Result.success(ModelProbeResult(null, 200, ""))
                else -> ok
            }
        }
        assertEquals(ModelProbeStatus.Failed, statuses[models[0].id])
        assertEquals(ModelProbeStatus.TimedOut, statuses[models[1].id])
        assertEquals(ModelProbeStatus.Failed, statuses[models[2].id])
        assertEquals(ModelProbeStatus.Success(null, 200), statuses[models[3].id])
        assertEquals(3, statuses.values.count { it == ModelProbeStatus.Success(621, 2380) })
    }

    @Test
    fun `selection cannot change or start twice during a bounded batch`() = runBlocking {
        val batch = ModelBatchState()
        batch.toggleAll(models)
        val started = mutableListOf<Uuid>()
        val release = CompletableDeferred<Unit>()
        batch.start(this, models) { model ->
            started += model.id
            release.await()
            ok
        }
        batch.toggle(models.first().id)
        batch.toggleAll(models)
        batch.start(this, models) { throw AssertionError("duplicate request") }
        withTimeout(2000) { while (started.size < 3) yield() }
        assertEquals(3, started.size)
        assertEquals(4, batch.statuses.values.count { it == ModelProbeStatus.Queued })
        assertEquals(7, batch.selected.size)
        release.complete(Unit)
        withTimeout(2000) { while (batch.running) yield() }
        assertEquals(models.size, started.size)
        assertEquals(batch.selected, started.toSet())
        assertEquals(7, batch.completed)
        batch.toggleAll(models)
        assertFalse(batch.selecting)
    }

    @Test
    fun `stop keeps completed timings and cancels active and queued work`() = runBlocking {
        val batch = ModelBatchState()
        batch.toggleAll(models)
        var calls = 0
        batch.start(this, models) { model ->
            calls++
            if (model == models.first()) ok else awaitCancellation()
        }
        withTimeout(2000) { while (calls < 4) yield() }
        batch.stop()
        withTimeout(2000) { while (batch.running) yield() }
        assertEquals(4, calls)
        assertEquals(1, batch.completed)
        assertEquals(ModelProbeStatus.Success(621, 2380), batch.statuses[models.first().id])
        assertEquals(6, batch.statuses.values.count { it == ModelProbeStatus.Cancelled })
        batch.exit()
        assertFalse(batch.selecting)
        assertEquals(7, batch.statuses.size)
    }

    @Test
    fun `leaving selection immediately cancels all scheduled requests`() = runBlocking {
        val batch = ModelBatchState()
        batch.toggleAll(models)
        batch.start(this, models) { throw AssertionError("unexpected request after exit") }
        batch.exit()
        withTimeout(2000) { while (batch.running) yield() }
        assertFalse(batch.selecting)
        assertEquals(7, batch.statuses.values.count { it == ModelProbeStatus.Cancelled })
    }

    @Test
    fun `clicking an active single probe again cancels it instead of restarting`() = runBlocking {
        val batch = ModelBatchState()
        var started = 0
        batch.toggleSingle(this, models[0]) {
            started++
            awaitCancellation()
        }
        withTimeout(2000) { while (started == 0) yield() }
        assertEquals(ModelProbeStatus.Running, batch.statuses[models[0].id])
        assertTrue(models[0].id in batch.singleProbing)

        batch.toggleSingle(this, models[0]) { throw AssertionError("restarted an active probe") }

        assertEquals(ModelProbeStatus.Cancelled, batch.statuses[models[0].id])
        assertTrue(batch.singleProbing.isEmpty())
        assertEquals(1, started)
    }

    @Test
    fun `single probe stores its result and can be run again`() = runBlocking {
        val batch = ModelBatchState()
        var attempts = 0
        batch.toggleSingle(this, models[0]) {
            attempts++
            ok
        }
        withTimeout(2000) { while (models[0].id in batch.singleProbing) yield() }
        assertEquals(ModelProbeStatus.Success(621, 2380), batch.statuses[models[0].id])

        batch.toggleSingle(this, models[0]) {
            attempts++
            Result.failure(ModelProbeEmptyResponseException())
        }
        withTimeout(2000) { while (models[0].id in batch.singleProbing) yield() }
        assertEquals(ModelProbeStatus.Failed, batch.statuses[models[0].id])
        assertEquals(2, attempts)
    }

    @Test
    fun `starting a batch cancels individual probes first`() = runBlocking {
        val batch = ModelBatchState()
        val release = CompletableDeferred<Unit>()
        batch.toggleSingle(this, models[0]) {
            release.await()
            ok
        }
        withTimeout(2000) { while (models[0].id !in batch.singleProbing) yield() }

        batch.toggleAll(models)
        batch.start(this, listOf(models[1])) { ok }

        assertEquals(ModelProbeStatus.Cancelled, batch.statuses[models[0].id])
        assertTrue(batch.singleProbing.isEmpty())
        withTimeout(2000) { while (batch.running) yield() }
        assertEquals(ModelProbeStatus.Success(621, 2380), batch.statuses[models[1].id])
    }

    @Test
    fun `stop and model removal cancel in-flight single probes`() = runBlocking {
        val batch = ModelBatchState()
        batch.toggleSingle(this, models[0]) { awaitCancellation() }
        withTimeout(2000) { while (models[0].id !in batch.singleProbing) yield() }
        batch.stop()
        assertEquals(ModelProbeStatus.Cancelled, batch.statuses[models[0].id])
        assertTrue(batch.singleProbing.isEmpty())

        var started = false
        var cancelled = false
        batch.toggleSingle(this, models[1]) {
            started = true
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        withTimeout(2000) { while (!started) yield() }
        batch.reconcile(models.filterNot { it.id == models[1].id })
        withTimeout(2000) { while (!cancelled) yield() }
        assertTrue(cancelled)
        assertTrue(batch.singleProbing.isEmpty())
        assertFalse(models[1].id in batch.statuses)
    }
}
