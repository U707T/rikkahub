package me.rerere.rikkahub.ui.pages.setting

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
import me.rerere.ai.agent.RetryError
import me.rerere.ai.agent.RetrySettings
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem

@Composable
internal fun RetrySettingsDialog(settings: RetrySettings, onSave: (RetrySettings) -> Unit, onDismiss: () -> Unit) {
    var allCount by remember {
        mutableStateOf(
            (if (settings.allErrors && settings.allErrorsRetries == 0) {
                settings.maxRetries
            } else {
                settings.allErrorsRetries
            }).toString(),
        )
    }
    var exponential by remember { mutableStateOf(settings.exponential) }
    var count by remember { mutableStateOf(settings.maxRetries.toString()) }
    var initial by remember { mutableStateOf(settings.initialDelaySeconds.toString()) }
    var ceiling by remember { mutableStateOf(settings.maxDelaySeconds.toString()) }
    var overrides by remember { mutableStateOf(settings.overrides.mapValues { it.value.toString() }) }
    val counts = 0..RetrySettings.MAX_RETRIES
    val seconds = 1..RetrySettings.MAX_DELAY
    val validAll = allCount.toIntOrNull() in counts
    val validCount = count.toIntOrNull() in counts
    val validInitial = initial.toIntOrNull() in seconds
    val validCeiling = ceiling.toIntOrNull() in (initial.toIntOrNull() ?: 1)..seconds.last
    val valid = validAll && validCount && validInitial && validCeiling &&
        overrides.values.all { it.toIntOrNull() in counts }

    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.setting_retry_rules)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RetryNumber(
                    label = stringResource(R.string.setting_retry_all_count),
                    value = allCount,
                    invalid = !validAll,
                    supportingText = stringResource(R.string.setting_retry_all_count_desc),
                ) { allCount = it }
                CardGroup {
                    switchItem(
                        checked = exponential,
                        onCheckedChange = { exponential = it },
                        headlineContent = { Text(stringResource(R.string.setting_retry_exponential)) },
                    )
                }
                RetryNumber(stringResource(R.string.setting_retry_count), count, !validCount) { count = it }
                RetryNumber(stringResource(R.string.setting_retry_initial), initial, !validInitial) { initial = it }
                RetryNumber(stringResource(R.string.setting_retry_ceiling), ceiling, !validCeiling) { ceiling = it }
                Text(stringResource(R.string.setting_retry_overrides), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.setting_retry_overrides_desc), style = MaterialTheme.typography.bodySmall)
                for (type in RetryError.entries) {
                    val value = overrides[type].orEmpty()
                    RetryNumber(stringResource(type.label), value, value.isNotEmpty() && value.toIntOrNull() !in counts) {
                        overrides = if (it.isEmpty()) overrides - type else overrides + (type to it)
                    }
                }
                TextButton(onClick = {
                    val defaults = RetrySettings()
                    allCount = defaults.allErrorsRetries.toString()
                    exponential = defaults.exponential
                    count = defaults.maxRetries.toString()
                    initial = defaults.initialDelaySeconds.toString()
                    ceiling = defaults.maxDelaySeconds.toString()
                    overrides = emptyMap()
                }) { Text(stringResource(R.string.setting_model_page_reset_to_default)) }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(RetrySettings(
                    allErrors = allCount.toInt() > 0,
                    allErrorsRetries = allCount.toInt(),
                    maxRetries = count.toInt(),
                    initialDelaySeconds = initial.toInt(),
                    maxDelaySeconds = ceiling.toInt(),
                    exponential = exponential,
                    overrides = overrides.mapValues { it.value.toInt() },
                ))
            }) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RetryNumber(
    label: String,
    value: String,
    invalid: Boolean,
    supportingText: String? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) onChange(it) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        supportingText = supportingText?.let { { Text(it) } },
        isError = invalid,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

private val RetryError.label: Int
    get() = when (this) {
        RetryError.NETWORK -> R.string.setting_retry_network
        RetryError.TIMEOUT -> R.string.setting_retry_timeout
        RetryError.RATE_LIMIT -> R.string.setting_retry_rate_limit
        RetryError.SERVER -> R.string.setting_retry_server
        RetryError.AUTH -> R.string.setting_retry_auth
        RetryError.CLIENT -> R.string.setting_retry_client
        RetryError.EMPTY -> R.string.setting_retry_empty
        RetryError.OTHER -> R.string.setting_retry_other
    }
