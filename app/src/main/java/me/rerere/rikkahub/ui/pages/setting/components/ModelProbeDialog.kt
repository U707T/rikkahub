package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ModelProbeResult
import me.rerere.rikkahub.data.ai.probeModel
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.ui.theme.extendColors
import org.koin.compose.koinInject

private sealed interface ProbeUiState {
    data object Idle : ProbeUiState
    data object Running : ProbeUiState
    data class Success(val result: ModelProbeResult, val text: String) : ProbeUiState
    data class Failure(val error: Throwable) : ProbeUiState
}

/**
 * 单模型测活对话框：显示首字时间、完整回传时间和返回内容，失败时自动重试。
 */
@Composable
fun ModelProbeDialog(
    provider: ProviderSetting,
    model: Model,
    onDismissRequest: () -> Unit,
) {
    val providerManager = koinInject<ProviderManager>()
    val scope = rememberCoroutineScope()
    var autoRetry by remember { mutableStateOf(true) }
    var state by remember { mutableStateOf<ProbeUiState>(ProbeUiState.Idle) }
    var retryHint by remember { mutableStateOf<String?>(null) }

    fun formatMs(ms: Long): String = "${ms} ms"

    fun runProbe() {
        // 和聊天一致：模型设置了提供商重写时用重写后的配置
        val providerSetting = model.findProvider(listOf(provider)) ?: provider
        val providerImpl = providerManager.getProviderByType(providerSetting)
        state = ProbeUiState.Running
        retryHint = null
        scope.launch {
            val result = probeModel(
                provider = providerImpl,
                providerSetting = providerSetting,
                model = model,
                retryPolicy = if (autoRetry) RetryPolicy.NETWORK else RetryPolicy.NONE,
                onRetry = { attempt ->
                    retryHint = "Retry ${attempt.retry}/${attempt.maxRetries} in ${attempt.delay}"
                },
            )
            retryHint = null
            state = result.fold(
                onSuccess = { probe ->
                    ProbeUiState.Success(probe, probe.text.trim().take(300))
                },
                onFailure = { error ->
                    ProbeUiState.Failure(error)
                },
            )
        }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(stringResource(R.string.setting_provider_page_probe))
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.setting_provider_page_probe_retry_on),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = autoRetry, onCheckedChange = { autoRetry = it })
                }
                when (val current = state) {
                    ProbeUiState.Idle -> Text(
                        text = stringResource(R.string.setting_provider_page_probe_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    ProbeUiState.Running -> {
                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = retryHint ?: stringResource(R.string.setting_provider_page_probe_running),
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
                                    ?: stringResource(R.string.setting_provider_page_probe_no_text),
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
                        if (probe.retries > 0) {
                            Text(
                                text = stringResource(
                                    R.string.setting_provider_page_probe_retried,
                                    probe.retries,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = MaterialTheme.shapes.small,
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
                        text = "${stringResource(R.string.setting_provider_page_probe_failed)}: " +
                            (current.error.message ?: current.error.javaClass.simpleName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.extendColors.red6,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { runProbe() },
                enabled = state !is ProbeUiState.Running,
            ) {
                Text(stringResource(R.string.setting_provider_page_test))
            }
        },
    )
}
