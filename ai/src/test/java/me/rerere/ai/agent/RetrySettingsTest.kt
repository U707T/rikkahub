package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.rerere.ai.util.HttpException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.seconds

class RetrySettingsTest {
    @Test
    fun `old defaults and custom overrides survive JSON round trips`() {
        assertEquals(RetrySettings(), Json.decodeFromString<RetrySettings>("{}"))
        val settings = RetrySettings(allErrors = true, overrides = mapOf(RetryError.AUTH to 0, RetryError.SERVER to 7))
        assertEquals(settings, Json.decodeFromString<RetrySettings>(Json.encodeToString(settings)))
    }

    @Test
    fun `all request errors still exclude cancellation fatal errors and billable resubmissions`() {
        val settings = RetrySettings(allErrors = true)
        val policy = settings.policy()
        for (status in listOf(400, 401, 403, 404, 408, 409, 429, 500, 501, 599)) {
            assertTrue(policy.retryOn(HttpException("failed", status)))
        }
        assertTrue(policy.retryOn(IllegalStateException()))
        assertFalse(policy.retryOn(CancellationException()))
        assertFalse(policy.retryOn(AssertionError()))
        assertFalse(policy.retryOn(HttpException("slow down", 429, 31.seconds)))
        val media = settings.policy(connectionOnly = true)
        assertTrue(media.retryOn(ConnectException()))
        assertFalse(media.retryOn(SocketTimeoutException()))
        assertFalse(media.retryOn(HttpException("gateway", 503)))
    }

    @Test
    fun `all errors retry count applies to every error unless overridden`() = runTest {
        for ((type, error) in mapOf(
            RetryError.AUTH to HttpException("denied", 403),
            RetryError.CLIENT to HttpException("bad", 422),
            RetryError.SERVER to HttpException("server", 501),
            RetryError.NETWORK to ConnectException(),
            RetryError.TIMEOUT to SocketTimeoutException(),
            RetryError.RATE_LIMIT to HttpException("busy", 429),
            RetryError.EMPTY to EmptyModelResponseException(),
            RetryError.OTHER to IllegalStateException(),
        )) {
            var calls = 0
            val settings = RetrySettings(allErrorsRetries = 2)
            val failure = runCatching {
                withRetry(settings.policy()) { calls++; throw error }
            }.exceptionOrNull()
            assertEquals("$type", error, failure)
            assertEquals("$type", 3, calls)
        }
        assertFalse(RetrySettings().policy().retryOn(HttpException("denied", 403)))
        var calls = 0
        runCatching {
            withRetry(RetrySettings(allErrorsRetries = 2, overrides = mapOf(RetryError.AUTH to 1)).policy()) {
                calls++
                throw HttpException("denied", 403)
            }
        }
        assertEquals(2, calls)
    }

    @Test
    fun `gateway and transient server statuses retry by default`() {
        val policy = RetrySettings().policy()
        for (status in listOf(408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524, 527, 529, 530, 599)) {
            assertTrue("HTTP $status", policy.retryOn(HttpException("HTTP $status", status)))
        }
        for (status in listOf(501, 505, 506, 525, 526)) {
            assertFalse("HTTP $status", policy.retryOn(HttpException("HTTP $status", status)))
        }
    }

    @Test
    fun `zero disables a category and a positive override can opt into a permanent error`() = runTest {
        for ((type, error) in mapOf(
            RetryError.AUTH to HttpException("denied", 403),
            RetryError.CLIENT to HttpException("bad", 422),
            RetryError.SERVER to HttpException("server", 501),
            RetryError.NETWORK to ConnectException(),
            RetryError.TIMEOUT to SocketTimeoutException(),
            RetryError.RATE_LIMIT to HttpException("busy", 429),
            RetryError.EMPTY to EmptyModelResponseException(),
            RetryError.OTHER to IllegalStateException(),
        )) {
            for (limit in listOf(0, 2)) {
                var calls = 0
                val settings = RetrySettings(allErrors = limit == 0, overrides = mapOf(type to limit))
                val failure = runCatching {
                    withRetry(settings.policy()) { calls++; throw error }
                }.exceptionOrNull()
                assertEquals(error, failure)
                assertEquals(limit + 1, calls)
            }
        }
    }

    @Test
    fun `changing error types does not reset the budget`() = runTest {
        var calls = 0
        val rules = RetrySettings(maxRetries = 5, overrides = mapOf(RetryError.RATE_LIMIT to 1))
        val error = runCatching {
            withRetry(rules.policy()) {
                if (++calls == 1) throw IOException()
                throw HttpException("busy", 429)
            }
        }.exceptionOrNull()
        assertTrue(error is HttpException)
        assertEquals(2, calls)
    }

    @Test
    fun `fixed or exponential backoff respects retry after and delay ceiling`() = runTest {
        for (exponential in listOf(false, true)) {
            val rules = RetrySettings(initialDelaySeconds = 2, maxDelaySeconds = 5, exponential = exponential)
            val attempts = mutableListOf<RetryAttempt>()
            withRetry(rules.policy(), onRetry = { attempts += it }) {
                if (attempts.isEmpty()) throw HttpException("busy", 429, 3.seconds)
                if (attempts.size < 3) throw IOException()
            }
            assertEquals(if (exponential) listOf(3L, 4L, 5L) else listOf(3L, 2L, 2L), attempts.map { it.delay.inWholeSeconds })
        }
    }

    @Test
    fun `openrouter admission timeouts wait longer before retrying`() = runTest {
        val delays = mutableListOf<Long>()
        val error = runCatching {
            withRetry(RetrySettings().policy(), onRetry = { delays += it.delay.inWholeSeconds }) {
                throw HttpException("admission", 429, limitSource = "openrouter_admission_control")
            }
        }.exceptionOrNull()

        assertTrue(error is HttpException)
        assertEquals(listOf(5L, 15L, 30L), delays)
    }

    @Test
    fun `openrouter admission retry after is capped at one minute`() = runTest {
        var calls = 0
        val delays = mutableListOf<Long>()
        val error = runCatching {
            withRetry(RetrySettings(maxRetries = 1).policy(), onRetry = { delays += it.delay.inWholeSeconds }) {
                calls++
                throw HttpException(
                    "admission",
                    429,
                    retryAfter = 120.seconds,
                    limitSource = "openrouter_admission_control",
                )
            }
        }.exceptionOrNull()

        assertTrue(error is HttpException)
        assertEquals(2, calls)
        assertEquals(listOf(60L), delays)
    }
}
