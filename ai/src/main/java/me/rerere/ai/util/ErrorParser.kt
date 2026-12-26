package me.rerere.ai.util

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HttpException(
    message: String,
    val statusCode: Int? = null,
    val retryAfter: Duration? = null,
    /** OpenRouter 在 error.metadata.limit_source 里给出的限制来源 */
    val limitSource: String? = null,
) : RuntimeException(message)

internal fun Response.modelHttpError(): HttpException {
    val retryAfter = header("Retry-After")?.trim()?.toLongOrNull()?.coerceAtLeast(0)?.seconds
        ?: headers.getDate("Retry-After")?.let { (it.time - System.currentTimeMillis()).coerceAtLeast(0).milliseconds }
    var limitSource: String? = null
    // Keep the status even if a gateway sends HTML, an empty body or a broken stream.
    val detail = try {
        use {
            val body = it.peekBody(16 * 1024L).string().trimStart()
            if (body.startsWith('{') || body.startsWith('[')) {
                val element = Json.parseToJsonElement(body)
                limitSource = ((element as? JsonObject)?.get("error") as? JsonObject)
                    ?.get("metadata")
                    ?.let { metadata -> (metadata as? JsonObject)?.get("limit_source") as? JsonPrimitive }
                    ?.contentOrNull
                element.parseErrorDetail().message
            } else {
                null
            }
        }
    } catch (_: java.io.IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
    val message = if (detail.isNullOrBlank()) "HTTP $code" else "HTTP $code: $detail"
    return HttpException(message, code, retryAfter, limitSource)
}

internal fun modelStreamFailure(cause: Throwable?, response: Response?): Throwable = when {
    cause is CancellationException -> cause
    response != null && !response.isSuccessful -> response.modelHttpError()
    cause != null -> cause
    else -> IllegalStateException("Model stream failed")
}

private val ERROR_DETAIL_FIELDS = listOf("error", "detail", "message", "description")
private val ERROR_STATUS_FIELDS = listOf("code", "statusCode", "status")

fun JsonElement.parseErrorDetail(): HttpException = parseErrorDetail(inheritedStatus = null)

private fun JsonElement.parseErrorDetail(inheritedStatus: Int?): HttpException = when (this) {
    is JsonObject -> {
        // 错误码可能和 message 平级，也可能只出现在外层；内层能识别时优先内层
        val status = httpStatusOf(this) ?: inheritedStatus
        val foundField = ERROR_DETAIL_FIELDS.firstOrNull { this[it] != null }
        if (foundField != null) {
            this.getValue(foundField).parseErrorDetail(status)
        } else {
            HttpException(Json.encodeToString(JsonElement.serializer(), this), status)
        }
    }

    is JsonArray -> {
        if (this.isEmpty()) {
            HttpException("Unknown error: Empty JSON array", inheritedStatus)
        } else {
            this.first().parseErrorDetail(inheritedStatus)
        }
    }

    is JsonPrimitive -> {
        HttpException(this.jsonPrimitive.content, inheritedStatus)
    }

    else -> {
        HttpException(Json.encodeToString(JsonElement.serializer(), this), inheritedStatus)
    }
}

/** 只把 1xx–5xx 的数字当作 HTTP 状态；1211 这类业务错误码仍保留为普通错误。 */
private fun httpStatusOf(element: JsonObject): Int? {
    for (field in ERROR_STATUS_FIELDS) {
        val code = (element[field] as? JsonPrimitive)?.content?.toIntOrNull() ?: continue
        if (code in 100..599) return code
    }
    return null
}
