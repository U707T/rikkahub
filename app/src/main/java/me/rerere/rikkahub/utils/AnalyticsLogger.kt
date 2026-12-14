package me.rerere.rikkahub.utils

import android.os.Bundle
import com.google.firebase.Firebase
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.analytics.analytics
import me.rerere.rikkahub.BuildConfig

/**
 * 埋点入口。
 *
 * 上游仓库要求提供 `app/google-services.json` 才能初始化 Firebase；这个自建包没有也不使用上游的
 * Firebase 项目，`app/build.gradle.kts` 在缺少该文件时不应用 Google Services 插件（`FIREBASE_ENABLED = false`），
 * 此时这里是空实现：调用方照常调用，不会触发 Firebase 初始化，也不会因为没初始化而崩溃。
 */
class AnalyticsLogger {
    private val firebase: FirebaseAnalytics? = if (BuildConfig.FIREBASE_ENABLED) Firebase.analytics else null

    fun logEvent(name: String, params: Bundle? = null) {
        runCatching { firebase?.logEvent(name, params) }
    }
}
