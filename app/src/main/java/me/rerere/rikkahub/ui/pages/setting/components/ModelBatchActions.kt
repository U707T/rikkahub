package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Connect
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ModelProbeStatus
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.ui.components.RikkaConfirmDialog
import kotlin.uuid.Uuid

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

@Composable
internal fun ModelProbeStatusLine(status: ModelProbeStatus) {
    when (status) {
        is ModelProbeStatus.Success -> FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val first = status.firstTokenMs
            if (first == null) {
                Tag(type = TagType.WARNING) { Text(stringResource(R.string.setting_provider_page_probe_no_first_token)) }
            } else {
                ProbeTimeTag(stringResource(R.string.setting_provider_page_probe_first_s, first / 1000.0), first, 1000, 3000)
            }
            ProbeTimeTag(
                stringResource(R.string.setting_provider_page_probe_total_s, status.totalMs / 1000.0),
                status.totalMs, 3000, 10000,
            )
        }
        ModelProbeStatus.Queued -> Tag { Text(stringResource(R.string.setting_provider_page_probe_queued)) }
        ModelProbeStatus.Running -> Tag(type = TagType.INFO) { Text(stringResource(R.string.setting_provider_page_probe_running)) }
        ModelProbeStatus.TimedOut -> Tag(type = TagType.ERROR) { Text(stringResource(R.string.setting_provider_page_probe_timed_out)) }
        ModelProbeStatus.Failed -> Tag(type = TagType.ERROR) { Text(stringResource(R.string.setting_provider_page_probe_failed)) }
        ModelProbeStatus.Cancelled -> Tag { Text(stringResource(R.string.setting_provider_page_probe_cancelled)) }
    }
}

@Composable
private fun ProbeTimeTag(label: String, ms: Long, fast: Long, moderate: Long) {
    val type = when {
        ms <= fast -> TagType.SUCCESS
        ms <= moderate -> TagType.WARNING
        else -> TagType.ERROR
    }
    Tag(type = type) {
        if (type == TagType.SUCCESS) Text(label, color = MaterialTheme.extendColors.green9) else Text(label)
    }
}
