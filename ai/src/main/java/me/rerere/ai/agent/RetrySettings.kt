package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import me.rerere.ai.util.HttpException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class EmptyModelResponseException(message: String = "Empty model response") : IllegalStateException(message)

@Serializable
enum class RetryError {
    NETWORK, TIMEOUT, RATE_LIMIT, SERVER, AUTH, CLIENT, EMPTY, OTHER;

    companion object {
        fun of(error: Throwable): RetryError = when (error) {
            is EmptyModelResponseException -> EMPTY
            is SocketTimeoutException -> TIMEOUT
            is HttpException -> when (error.statusCode) {
                408 -> TIMEOUT
                429 -> RATE_LIMIT
                401, 403 -> AUTH
                in 400..499 -> CLIENT
                in 500..599 -> SERVER
                else -> OTHER
            }
            is FileNotFoundException, is SSLHandshakeException, is SSLPeerUnverifiedException -> OTHER
            is IOException -> NETWORK
            else -> OTHER
        }
    }
}

/**
 * 代理和 CDN 回源失败时返回的非标准 5xx（Cloudflare 520–527、530 等）。
 * 这些状态表示上游暂时不可达，和 502/503 一样按暂时性故障处理。
 */
internal val GATEWAY_HTTP_STATUS = setOf(520, 521, 522, 523, 524, 527, 530)

/** 重试也不会自愈的 5xx：501 未实现、505/506 协议不支持、525/526 源站 TLS 配置错误。 */
private val PERMANENT_SERVER_STATUS = setOf(501, 505, 506, 525, 526)

/** 默认会自动重试的 HTTP 状态：超时、限流，以及除永久性错误外的全部 5xx。 */
internal val RETRYABLE_HTTP_STATUS = ((500..599).toSet() - PERMANENT_SERVER_STATUS) + setOf(408, 429)

/** 网关回源失败：错误来自中间代理，源站恢复后重试才可能成功。 */
internal fun Throwable.isGatewayFailure(): Boolean =
    this is HttpException && statusCode?.let { it in GATEWAY_HTTP_STATUS } == true

@Serializable
data class RetrySettings(
    /** 兼容旧的开关；新设置请用 [allErrorsRetries]。 */
    val allErrors: Boolean = false,
    /**
     * 对所有请求错误的重试次数。0 关闭（只重试暂时性故障）；
     * 1–20 会让包括鉴权失败、参数错误在内的所有请求错误都重试这么多次。
     */
    val allErrorsRetries: Int = 0,
    val maxRetries: Int = 3,
    val initialDelaySeconds: Int = 1,
    val maxDelaySeconds: Int = 30,
    val exponential: Boolean = true,
    val overrides: Map<RetryError, Int> = emptyMap(),
) {
    fun policy(connectionOnly: Boolean = false): RetryPolicy {
        val ceiling = maxDelaySeconds.coerceIn(1, MAX_DELAY).seconds
        val allErrorsLimit = allErrorsRetries.coerceIn(0, MAX_RETRIES)
        // 所有错误统一次数时，用它覆盖每个错误类型的默认上限；单独的类型设置优先
        val limits = buildMap {
            if (allErrorsLimit > 0) RetryError.entries.forEach { put(it, allErrorsLimit) }
            putAll(overrides)
        }.mapValues { it.value.coerceIn(0, MAX_RETRIES) }
        return RetryPolicy(
            maxRetries = maxRetries.coerceIn(0, MAX_RETRIES),
            initialDelay = initialDelaySeconds.coerceIn(1, MAX_DELAY).seconds.coerceAtMost(ceiling),
            maxDelay = ceiling,
            exponential = exponential,
            overrides = limits,
            retryOn = { error ->
                when {
                    error !is Exception || error is CancellationException || error is StreamChunkHandlingException -> false
                    connectionOnly -> error is UnknownHostException || error is ConnectException || error is NoRouteToHostException
                    // OpenRouter 的准入 429 只在请求发出前拒绝，按它的恢复节奏等待，不受普通延迟上限影响
                    error.isAdmissionTimeout() -> true
                    error is HttpException && (error.retryAfter ?: Duration.ZERO) > ceiling -> false
                    allErrors || allErrorsLimit > 0 || RetryError.of(error) in overrides -> true
                    error is HttpException -> error.statusCode?.let { it in RETRYABLE_HTTP_STATUS } == true
                    else -> RetryError.of(error) in setOf(RetryError.NETWORK, RetryError.TIMEOUT)
                }
            },
        )
    }

    companion object {
        const val MAX_RETRIES = 20
        const val MAX_DELAY = 300
    }
}
