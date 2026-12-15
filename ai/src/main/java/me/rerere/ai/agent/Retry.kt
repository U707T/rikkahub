package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen
import me.rerere.ai.util.HttpException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * 请求模型失败时的重试策略：最多重试 [maxRetries] 次，等待时间从 [initialDelay] 开始每次翻倍。
 *
 * 默认只重试 [IOException]，也就是连不上、超时、读到一半断开这类网络故障。
 */
data class RetryPolicy(
    val maxRetries: Int,
    val initialDelay: Duration = 1.seconds,
    val retryOn: (Throwable) -> Boolean = { it is IOException },
) {
    companion object {
        val NONE = RetryPolicy(maxRetries = 0)

        /** 网络自动重试：只重试暂时性故障，服务端要求长时间等待时直接返回错误。 */
        val NETWORK = RetryPolicy(maxRetries = 3, retryOn = { error ->
            when (error) {
                is HttpException -> error.statusCode in setOf(408, 429, 500, 502, 503, 504, 529) &&
                    (error.retryAfter ?: Duration.ZERO) <= 30.seconds
                is FileNotFoundException, is SSLHandshakeException, is SSLPeerUnverifiedException -> false
                else -> error is IOException
            }
        })

        /** 可能计费的媒体任务只重试建连失败，读超时时服务端可能已经在生成。 */
        val CONNECTION = NETWORK.copy(retryOn = {
            it is UnknownHostException || it is ConnectException || it is NoRouteToHostException
        })
    }
}

/** 第 [retry] 次重试（共 [maxRetries] 次）将在 [delay] 后开始，[cause] 是上一次失败的原因 */
data class RetryAttempt(
    val cause: Throwable,
    val retry: Int,
    val maxRetries: Int,
    val delay: Duration,
)

private suspend fun RetryPolicy.nextAttempt(error: Throwable, retries: Int): RetryAttempt? {
    // 停止生成时底层也可能以 IOException("canceled") 收尾，不能重新拉起请求。
    currentCoroutineContext().ensureActive()
    if (error is CancellationException || retries >= maxRetries || !retryOn(error)) return null
    val backoff = initialDelay * (1 shl retries)
    val retryAfter = (error as? HttpException)?.retryAfter ?: Duration.ZERO
    return RetryAttempt(error, retries + 1, maxRetries, maxOf(backoff, retryAfter))
}

/** 只重收上游流，不把下游 UI 或存储异常当成网络故障。 */
fun <T> Flow<T>.retryWithPolicy(policy: RetryPolicy): Flow<T> = retryWhen { error, retries ->
    val attempt = policy.nextAttempt(error, retries.toInt()) ?: return@retryWhen false
    delay(attempt.delay)
    true
}

/**
 * 按 [policy] 执行 [block]：失败且允许重试时先调用 [onRetry]，等待后再执行一次。
 */
suspend fun <T> withRetry(
    policy: RetryPolicy,
    onRetry: suspend (RetryAttempt) -> Unit = {},
    block: suspend () -> T,
): T {
    var retries = 0
    while (true) {
        try {
            return block()
        } catch (error: Throwable) {
            val attempt = policy.nextAttempt(error, retries) ?: throw error
            retries = attempt.retry
            onRetry(attempt)
            delay(attempt.delay)
        }
    }
}
