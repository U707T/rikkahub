package me.rerere.ai.agent

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import me.rerere.ai.util.modelHttpError
import me.rerere.ai.util.modelStreamFailure
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLPeerUnverifiedException

class ModelHttpRetryTest {
    private fun response(status: Int, body: String = "", retryAfter: String? = null): Response =
        Response.Builder()
            .request(Request.Builder().url("https://example.invalid/").build())
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("")
            .body(body.toResponseBody())
            .apply { retryAfter?.let { header("Retry-After", it) } }
            .build()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `both request types respect the larger of backoff and retry after`() = runTest {
        var calls = 0
        val result = withRetry(RetryPolicy.NETWORK) {
            when (++calls) {
                1 -> throw modelStreamFailure(null, response(429, retryAfter = "5"))
                2 -> throw response(503, "<html>unavailable</html>", "1").modelHttpError()
                else -> "ok"
            }
        }
        assertEquals("ok", result)
        assertEquals(7_000L, currentTime)
    }

    @Test
    fun `empty and non JSON failures still carry the HTTP status`() {
        for (status in listOf(408, 429, 500, 502, 503, 504, 529)) {
            for (body in listOf("", "<html>error</html>")) {
                val error = modelStreamFailure(null, response(status, body))
                assertEquals("HTTP $status", error.message)
                assertTrue(RetryPolicy.NETWORK.retryOn(error))
                assertFalse(RetryPolicy.CONNECTION.retryOn(error))
            }
        }
    }

    @Test
    fun `permanent errors and long waits are not retried`() {
        for (status in listOf(400, 401, 403, 404, 422)) {
            val error = response(status, """{"error":{"message":"invalid"}}""").modelHttpError()
            assertEquals("HTTP $status: invalid", error.message)
            assertFalse(RetryPolicy.NETWORK.retryOn(error))
        }
        assertFalse(RetryPolicy.NETWORK.retryOn(response(429, retryAfter = "60").modelHttpError()))
        assertFalse(RetryPolicy.NETWORK.retryOn(SSLPeerUnverifiedException("certificate")))
    }

    @Test
    fun `stream errors preserve the original cause and cannot close normally`() {
        val failure = IOException("lost connection")
        response(200).use { assertSame(failure, modelStreamFailure(failure, it)) }
        assertTrue(modelStreamFailure(null, null) is IllegalStateException)
    }
}
