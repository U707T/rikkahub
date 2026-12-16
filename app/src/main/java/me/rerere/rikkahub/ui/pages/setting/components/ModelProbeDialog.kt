package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelProbeSettings
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ModelProbeResult
import me.rerere.rikkahub.data.ai.probeModel
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import org.koin.compose.koinInject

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
