package me.rerere.rikkahub.data.ai

import me.rerere.ai.agent.RetryPolicy
import me.rerere.rikkahub.data.datastore.Settings

/** 所有提供商和模型共用网络偏好。测活和连接测试不参与重试。 */
internal fun Settings.retryPolicy() =
    if (networkSetting.enableAutoRetry) networkSetting.retrySettings.policy() else RetryPolicy.NONE

internal fun Settings.mediaSubmitRetryPolicy() =
    if (networkSetting.enableAutoRetry) networkSetting.retrySettings.policy(connectionOnly = true) else RetryPolicy.NONE
