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

@Serializable
data class RetrySettings(
    val allErrors: Boolean = false,
    val maxRetries: Int = 3,
    val initialDelaySeconds: Int = 1,
    val maxDelaySeconds: Int = 30,
    val exponential: Boolean = true,
    val overrides: Map<RetryError, Int> = emptyMap(),
) {
    fun policy(connectionOnly: Boolean = false): RetryPolicy {
        val ceiling = maxDelaySeconds.coerceIn(1, MAX_DELAY).seconds
        return RetryPolicy(
            maxRetries = maxRetries.coerceIn(0, MAX_RETRIES),
            initialDelay = initialDelaySeconds.coerceIn(1, MAX_DELAY).seconds.coerceAtMost(ceiling),
            maxDelay = ceiling,
            exponential = exponential,
            overrides = overrides.mapValues { it.value.coerceIn(0, MAX_RETRIES) },
            retryOn = { error ->
                when {
                    error !is Exception || error is CancellationException || error is StreamChunkHandlingException -> false
                    connectionOnly -> error is UnknownHostException || error is ConnectException || error is NoRouteToHostException
                    error is HttpException && (error.retryAfter ?: Duration.ZERO) > ceiling -> false
                    allErrors || RetryError.of(error) in overrides -> true
                    error is HttpException -> error.statusCode in setOf(408, 429, 500, 502, 503, 504, 529)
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
