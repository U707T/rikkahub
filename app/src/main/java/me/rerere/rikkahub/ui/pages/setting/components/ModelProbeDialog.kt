package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.agent.RetryAttempt
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ModelProbeEmptyResponseException
import me.rerere.rikkahub.data.ai.ModelProbeResult
import me.rerere.rikkahub.data.ai.ModelProbeTimeoutException
import me.rerere.rikkahub.data.ai.probeModel
import me.rerere.rikkahub.data.datastore.findProvider
import org.koin.compose.koinInject

private sealed interface ProbeUiState {
    data object Idle : ProbeUiState
    data object Running : ProbeUiState
    data class Success(val result: ModelProbeResult, val text: String) : ProbeUiState
    data class Failure(val error: Throwable) : ProbeUiState
}

/** 结果区最多显示的字符数，超出部分加省略号，避免超长回答把对话框撑成小说 */
private const val PROBE_TEXT_PREVIEW_LIMIT = 300

/**
 * 单模型测活对话框：显示首字时间、完整回传时间和返回内容，失败时自动重试。
 *
 * 关闭对话框会取消测活协程，不会留下后台请求。
 */
@Composable
fun ModelProbeDialog(
    provider: ProviderSetting,
    model: Model,
    onDismissRequest: () -> Unit,
) {
    val providerManager = koinInject<ProviderManager>()
    val scope = rememberCoroutineScope()
    var autoRetry by rememberSaveable { mutableStateOf(true) }
    var state by remember { mutableStateOf<ProbeUiState>(ProbeUiState.Idle) }
    var retryAttempt by remember { mutableStateOf<RetryAttempt?>(null) }

    // 退避等待结束后清掉「N 秒后开始」，否则重试请求还在跑时提示会一直挂着
    LaunchedEffect(retryAttempt) {
        val attempt = retryAttempt ?: return@LaunchedEffect
        delay(attempt.delay)
        retryAttempt = null
    }

    fun formatMs(ms: Long): String = "$ms ms"

    fun runProbe() {
        // 和聊天一致：模型设置了提供商重写时用重写后的配置
        val providerSetting = model.findProvider(listOf(provider)) ?: provider
        val providerImpl = providerManager.getProviderByType(providerSetting)
        state = ProbeUiState.Running
        retryAttempt = null
        scope.launch {
            val result = probeModel(
                provider = providerImpl,
                providerSetting = providerSetting,
                model = model,
                retryPolicy = if (autoRetry) RetryPolicy.NETWORK else RetryPolicy.NONE,
                onRetry = { attempt -> retryAttempt = attempt },
            )
            retryAttempt = null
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
                onFailure = { error ->
                    ProbeUiState.Failure(error)
                },
            )
        }
    }

    val running = state is ProbeUiState.Running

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
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = autoRetry,
                            role = Role.Switch,
                            enabled = !running,
                            onValueChange = { autoRetry = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.setting_provider_page_probe_retry_on),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = autoRetry,
                        onCheckedChange = null,
                        enabled = !running,
                    )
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
                            text = retryAttempt?.let { attempt ->
                                stringResource(
                                    R.string.setting_provider_page_probe_retrying,
                                    attempt.retry,
                                    attempt.maxRetries,
                                    attempt.delay.inWholeSeconds,
                                )
                            } ?: stringResource(R.string.setting_provider_page_probe_running),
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
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { runProbe() },
                enabled = !running,
            ) {
                Text(stringResource(R.string.setting_provider_page_test))
            }
        },
    )
}
