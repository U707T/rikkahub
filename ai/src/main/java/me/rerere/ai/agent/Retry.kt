package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen
import me.rerere.ai.util.HttpException
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * 各类错误共用一次请求的重试计数，切换错误类型不会重置计数。
 *
 * 默认只重试 [IOException]，也就是连不上、超时、读到一半断开这类网络故障。
 */
data class RetryPolicy(
    val maxRetries: Int,
    val initialDelay: Duration = 1.seconds,
    val maxDelay: Duration = 30.seconds,
    /**
     * 网关回源失败的等待下限：520/522/524 这类错误通常要等源站恢复，
     * 1 秒内重试往往还是同一个结果，先多等一会儿再占用重试次数。
     */
    val gatewayDelay: Duration = 3.seconds,
    val exponential: Boolean = true,
    val overrides: Map<RetryError, Int> = emptyMap(),
    val retryOn: (Throwable) -> Boolean = { it is IOException },
) {
    companion object {
        val NONE = RetryPolicy(maxRetries = 0)

        /** 网络自动重试：只重试暂时性故障，服务端要求长时间等待时直接返回错误。 */
        val NETWORK = RetrySettings().policy()

        /** 可能计费的媒体任务只重试建连失败，读超时时服务端可能已经在生成。 */
        val CONNECTION = RetrySettings().policy(connectionOnly = true)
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
    val limit = overrides[RetryError.of(error)] ?: maxRetries
    if (error is CancellationException || retries >= limit || !retryOn(error)) return null
    val backoff = if (exponential) initialDelay * (1 shl retries.coerceAtMost(30)) else initialDelay
    val retryAfter = (error as? HttpException)?.retryAfter ?: Duration.ZERO
    if (retryAfter > maxDelay) return null
    val gatewayFloor = if (error.isGatewayFailure()) gatewayDelay.coerceAtMost(maxDelay) else Duration.ZERO
    return RetryAttempt(error, retries + 1, limit, maxOf(backoff.coerceAtMost(maxDelay), retryAfter, gatewayFloor))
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
