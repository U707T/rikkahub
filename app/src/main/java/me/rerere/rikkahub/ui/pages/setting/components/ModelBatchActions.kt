package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Connect
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ModelProbeStatus
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.components.Tooltip
import kotlin.uuid.Uuid

internal val ModelProbeSlotWidth = 84.dp
internal val ModelProbeSlotHeight = 48.dp

@Composable
internal fun ModelBatchActions(
    batch: ModelBatchState,
    probeCount: Int,
    onProbe: () -> Unit,
    onDelete: (Set<Uuid>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = batch.selected
    var confirmDelete by remember(selected) { mutableStateOf(false) }
    HorizontalFloatingToolbar(
        expanded = true,
        colors = CustomColors.floatingToolbarColors,
        modifier = modifier,
    ) {
        if (batch.running) {
            CircularProgressIndicator(
                progress = { batch.completed.toFloat() / probeCount.coerceAtLeast(1) },
                modifier = Modifier.padding(horizontal = 12.dp).size(22.dp),
                strokeWidth = 3.dp,
            )
            Text(stringResource(R.string.setting_provider_page_probe_progress, batch.completed, probeCount))
            TextButton(onClick = batch::stop) { Text(stringResource(R.string.stop)) }
        } else {
            TextButton(onClick = { confirmDelete = true }) {
                Icon(HugeIcons.Delete01, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.width(12.dp))
            Button(enabled = probeCount > 0, onClick = onProbe) {
                Icon(HugeIcons.Connect, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.setting_provider_page_probe_selected, probeCount))
            }
        }
    }
    RikkaConfirmDialog(
        show = confirmDelete,
        title = stringResource(R.string.confirm_delete),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            confirmDelete = false
            onDelete(selected)
            batch.exit()
        },
        onDismiss = { confirmDelete = false },
    ) {
        Text(stringResource(R.string.setting_provider_page_delete_selected, selected.size))
    }
}

/**
 * 列表里的单模型测活图标。测活中图标会切换成旋转、呼吸的停止图标，再点一次即取消。
 */
@Composable
internal fun ModelProbeButton(
    probing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(if (probing) R.string.stop else R.string.setting_provider_page_probe)
    Tooltip(tooltip = { Text(label) }) {
        IconButton(onClick = onClick, modifier = modifier) {
            AnimatedContent(
                targetState = probing,
                transitionSpec = {
                    val enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.6f, animationSpec = tween(220))
                    val exit = fadeOut(tween(160)) + scaleOut(targetScale = 0.6f, animationSpec = tween(160))
                    enter togetherWith exit
                },
                label = "model_probe_icon",
            ) { testing ->
                if (testing) {
                    ProbingIcon(label)
                } else {
                    Icon(
                        imageVector = HugeIcons.Connect,
                        contentDescription = label,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProbingIcon(contentDescription: String) {
    val transition = rememberInfiniteTransition(label = "model_probe")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
        ),
        label = "model_probe_rotation",
    )
    val pulse by transition.animateFloat(
        initialValue = 0.9f,
        targetValue = 1.1f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "model_probe_pulse",
    )
    Icon(
        imageVector = HugeIcons.StopCircle,
        contentDescription = contentDescription,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .size(20.dp)
            .graphicsLayer {
                rotationZ = rotation
                scaleX = pulse
                scaleY = pulse
            },
    )
}

@Composable
internal fun ModelProbePanel(status: ModelProbeStatus, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp)
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant
    val colors = MaterialTheme.extendColors
    fun latencyColor(speed: ProbeSpeed) = when (speed) {
        ProbeSpeed.FAST -> colors.green8
        ProbeSpeed.MODERATE -> colors.orange8
        ProbeSpeed.SLOW -> colors.red8
        ProbeSpeed.UNKNOWN -> neutral
    }

    Box(
        modifier = modifier.widthIn(min = ModelProbeSlotWidth).heightIn(min = ModelProbeSlotHeight).padding(horizontal = 4.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (status is ModelProbeStatus.Success) {
            val first = status.firstTokenMs
            val total = status.totalMs
            val spokenFirst = if (first == null) stringResource(R.string.setting_provider_page_probe_no_first_token)
            else stringResource(R.string.setting_provider_page_probe_first_s, first / 1000.0)
            val spokenTotal = stringResource(R.string.setting_provider_page_probe_total_s, total / 1000.0)
            val numbers = style.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)
            val firstSpeed = first.probeSpeed(1000, 3000)
            val totalSpeed = total.probeSpeed(3000, 10000)
            Row(
                modifier = Modifier.height(IntrinsicSize.Min)
                    .clearAndSetSemantics { contentDescription = "$spokenFirst, $spokenTotal" },
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Spacer(Modifier.width(3.dp).fillMaxHeight().background(latencyColor(firstSpeed.slowest(totalSpeed)), CircleShape))
                Column {
                    Text(stringResource(R.string.setting_provider_page_probe_first_label), style = style, color = neutral)
                    Text(stringResource(R.string.setting_provider_page_probe_total_label), style = style, color = neutral)
                }
                Column {
                    Text(first.probeSeconds(), style = numbers, maxLines = 1, color = latencyColor(firstSpeed))
                    Text(total.probeSeconds(), style = numbers, maxLines = 1, color = latencyColor(totalSpeed))
                }
            }
        } else {
            val (label, color) = when (status) {
                ModelProbeStatus.Queued -> R.string.setting_provider_page_probe_queued to neutral
                ModelProbeStatus.Running -> R.string.setting_provider_page_probe_running to MaterialTheme.colorScheme.primary
                ModelProbeStatus.TimedOut -> R.string.setting_provider_page_probe_timed_out to MaterialTheme.colorScheme.error
                ModelProbeStatus.Cancelled -> R.string.setting_provider_page_probe_cancelled to neutral
                else -> R.string.setting_provider_page_probe_failed to MaterialTheme.colorScheme.error
            }
            Text(stringResource(label), style = style, color = color)
        }
    }
}
