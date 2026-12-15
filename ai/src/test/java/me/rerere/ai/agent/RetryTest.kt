package me.rerere.ai.agent

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class RetryTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `each stream attempt starts fresh with the shared retry budget`() = runTest {
        var calls = 0
        val snapshots = flow {
            calls++
            var text = ""
            if (calls <= 3) {
                text += "partial"
                emit(text)
                throw IOException("disconnected")
            }
            emit(text + "complete")
        }.retryWithPolicy(RetryPolicy.NETWORK).toList()

        assertEquals(listOf("partial", "partial", "partial", "complete"), snapshots)
        assertEquals(4, calls)
        assertEquals(7_000L, currentTime)
    }

    @Test
    fun `downstream errors never replay a stream`() = runTest {
        var calls = 0
        val error = runCatching {
            flow {
                calls++
                emit("ok")
            }.retryWithPolicy(RetryPolicy.NETWORK).collect { throw IOException("save failed") }
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(1, calls)
    }

    @Test
    fun `disabled policy sends both request types only once`() = runTest {
        var calls = 0
        val stream = flow<String> {
            calls++
            throw IOException("offline")
        }
        assertTrue(runCatching { stream.retryWithPolicy(RetryPolicy.NONE).toList() }.isFailure)
        assertTrue(runCatching {
            withRetry(RetryPolicy.NONE) {
                calls++
                throw IOException("offline")
            }
        }.isFailure)
        assertEquals(2, calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cancel during stream backoff stops retries`() = runTest {
        var calls = 0
        val job = launch {
            flow<String> {
                calls++
                throw IOException("offline")
            }.retryWithPolicy(RetryPolicy.NETWORK).toList()
        }
        runCurrent()
        job.cancelAndJoin()
        assertEquals(1, calls)
    }

    @Test
    fun `media retries connection failure but not a timeout after submission`() = runTest {
        var calls = 0
        val error = runCatching {
            withRetry(RetryPolicy.CONNECTION) {
                if (++calls == 1) throw ConnectException("offline")
                throw SocketTimeoutException("no reply")
            }
        }.exceptionOrNull()
        assertTrue(error is SocketTimeoutException)
        assertEquals(2, calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `io failures are retried with doubling delays`() = runTest {
        var calls = 0
        val attempts = mutableListOf<RetryAttempt>()

        val result = withRetry(RetryPolicy.NETWORK, onRetry = { attempts += it }) {
            calls++
            if (calls < 3) throw IOException("timeout")
            "ok"
        }

        assertEquals("ok", result)
        assertEquals(listOf(1, 2), attempts.map { it.retry })
        assertEquals(listOf(1.seconds, 2.seconds), attempts.map { it.delay })
        assertEquals(3_000L, currentTime)
    }

    @Test
    fun `gives up after max retries`() = runTest {
        var calls = 0

        val error = runCatching {
            withRetry(RetryPolicy.NETWORK) {
                calls++
                throw IOException("offline")
            }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals(4, calls)
    }

    @Test
    fun `other errors are thrown without retrying`() = runTest {
        var calls = 0

        val error = runCatching {
            withRetry(RetryPolicy.NETWORK) {
                calls++
                throw IllegalStateException("bad request")
            }
        }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertEquals(1, calls)
    }

    @Test
    fun `io failure caused by cancellation is not retried`() = runTest {
        var calls = 0

        val job = launch {
            withRetry(RetryPolicy(maxRetries = 3, initialDelay = Duration.ZERO)) {
                calls++
                // 停止生成时，底层连接会以 IOException("Canceled") 结束请求
                currentCoroutineContext().cancel()
                throw IOException("Canceled")
            }
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, calls)
    }
}
