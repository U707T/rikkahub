package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelProbeSettings
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ModelProbeEmptyResponseException
import me.rerere.rikkahub.data.ai.ModelProbeResult
import me.rerere.rikkahub.data.ai.ModelProbeStatus
import me.rerere.rikkahub.data.ai.ModelProbeTimeoutException
import me.rerere.rikkahub.data.ai.probeModel
import me.rerere.rikkahub.data.ai.toProbeStatus
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.ui.components.Tooltip
import org.koin.compose.koinInject

private sealed interface ProbeUiState {
    data object Running : ProbeUiState
    data class Success(val result: ModelProbeResult, val text: String) : ProbeUiState
    data class Failure(val error: Throwable) : ProbeUiState
}

/** 结果区最多显示的字符数，超出部分加省略号，避免超长回答把对话框撑成小说 */
private const val PROBE_TEXT_PREVIEW_LIMIT = 300

internal suspend fun ProviderManager.probeConfiguredModel(
    provider: ProviderSetting,
    model: Model,
    globalProbe: ModelProbeSettings,
): Result<ModelProbeResult> = try {
    // 和聊天一致：模型设置了提供商重写时用重写后的配置。
    val effective = model.findProvider(listOf(provider)) ?: provider
    probeModel(getProviderByType(effective), effective, model, globalProbe = globalProbe)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/**
 * 打开时测一次，显示首字时间、完整回传时间和返回内容。
 *
 * 关闭对话框会取消测活协程，不会留下后台请求。
 */
@Composable
internal fun ModelProbeDialog(
    provider: ProviderSetting,
    model: Model,
    onResult: (ModelProbeStatus) -> Unit,
    onSettings: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val providerManager = koinInject<ProviderManager>()
    val globalProbe = LocalSettings.current.networkSetting.modelProbe
    var runId by remember { mutableIntStateOf(0) }
    var state by remember(runId) { mutableStateOf<ProbeUiState>(ProbeUiState.Running) }

    fun formatMs(ms: Long): String = "$ms ms"

    LaunchedEffect(runId) {
        val result = providerManager.probeConfiguredModel(provider, model, globalProbe)
        onResult(result.toProbeStatus())
        state = result.fold(
            onSuccess = { probe ->
                val text = probe.text.trim()
                val preview = if (text.length > PROBE_TEXT_PREVIEW_LIMIT) {
                    text.take(PROBE_TEXT_PREVIEW_LIMIT) + "…"
                } else {
                    text
                }
                ProbeUiState.Success(probe, preview)
            },
            onFailure = { ProbeUiState.Failure(it) },
        )
    }

    val running = state is ProbeUiState.Running

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.setting_provider_page_probe), modifier = Modifier.weight(1f))
                val label = stringResource(R.string.setting_provider_page_probe_settings)
                Tooltip(tooltip = { Text(label) }) {
                    IconButton(onClick = onSettings) { Icon(HugeIcons.Settings03, contentDescription = label) }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = model.displayName.ifBlank { model.modelId },
                    style = MaterialTheme.typography.titleSmall,
                )
                when (val current = state) {
                    ProbeUiState.Running -> {
                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = stringResource(R.string.setting_provider_page_probe_running),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    is ProbeUiState.Success -> {
                        val probe = current.result
                        Text(
                            text = stringResource(
                                R.string.setting_provider_page_probe_first_token,
                                probe.firstTokenMs?.let(::formatMs)
                                    ?: stringResource(R.string.setting_provider_page_probe_no_first_token),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string.setting_provider_page_probe_total,
                                formatMs(probe.totalMs),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(
                                text = current.text.ifBlank {
                                    stringResource(R.string.setting_provider_page_probe_no_text)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }

                    is ProbeUiState.Failure -> Text(
                        text = when (val error = current.error) {
                            is ModelProbeEmptyResponseException -> stringResource(
                                R.string.setting_provider_page_probe_empty_response,
                            )

                            is ModelProbeTimeoutException -> stringResource(
                                R.string.setting_provider_page_probe_timeout,
                                error.timeout.inWholeSeconds,
                            )

                            else -> "${stringResource(R.string.setting_provider_page_probe_failed)}: " +
                                (error.message ?: error.javaClass.simpleName)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        dismissButton = {
            if (!running) {
                TextButton(onClick = { runId++ }) {
                    Text(stringResource(R.string.setting_provider_page_probe_again))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(if (running) R.string.cancel else R.string.common_confirm))
            }
        },
    )
}

@Composable
internal fun ModelProbeSettingsDialog(
    globalProbe: ModelProbeSettings,
    onSave: (ModelProbeSettings, Boolean) -> Unit,
    onDismiss: () -> Unit,
    model: Model? = null,
) {
    val initial = model?.probeForEditing(globalProbe) ?: globalProbe
    var useGlobal by remember(model?.id) { mutableStateOf(model?.useGlobalProbe == true) }
    var prompt by remember(model?.id) { mutableStateOf(initial.prompt) }
    var timeout by remember(model?.id) { mutableStateOf(initial.timeoutSeconds.toString()) }
    val validTimeout = timeout.toIntOrNull() in ModelProbeSettings.TIMEOUT_RANGE
    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = onDismiss,
        title = {
            val title = if (model == null) R.string.setting_probe_global else R.string.setting_provider_page_probe_settings
            Text(stringResource(title))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (model != null) {
                    Text(model.displayName.ifBlank { model.modelId }, style = MaterialTheme.typography.titleSmall)
                    CardGroup {
                        switchItem(
                            checked = useGlobal,
                            onCheckedChange = { useGlobal = it },
                            headlineContent = { Text(stringResource(R.string.setting_probe_follow_global)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = if (useGlobal) globalProbe.prompt else prompt,
                    onValueChange = { prompt = it },
                    label = { Text(stringResource(R.string.setting_provider_page_probe_prompt)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                    enabled = !useGlobal,
                    isError = !useGlobal && prompt.isBlank(),
                )
                OutlinedTextField(
                    value = if (useGlobal) globalProbe.timeoutSeconds.toString() else timeout,
                    onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) timeout = it },
                    label = { Text(stringResource(R.string.setting_provider_page_probe_seconds)) },
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !useGlobal,
                    isError = !useGlobal && !validTimeout,
                )
                if (!useGlobal) {
                    TextButton(onClick = {
                        val defaults = ModelProbeSettings()
                        prompt = defaults.prompt
                        timeout = defaults.timeoutSeconds.toString()
                    }) { Text(stringResource(R.string.setting_model_page_reset_to_default)) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = useGlobal || (prompt.isNotBlank() && validTimeout),
                onClick = {
                    val probe = if (useGlobal && model != null) model.probe else ModelProbeSettings(prompt, timeout.toInt())
                    onSave(probe, useGlobal)
                },
            ) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
