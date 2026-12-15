package me.rerere.ai.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HttpException(
    message: String,
    val statusCode: Int? = null,
    val retryAfter: Duration? = null,
) : RuntimeException(message)

internal fun Response.modelHttpError(): HttpException {
    val retryAfter = header("Retry-After")?.trim()?.toLongOrNull()?.coerceAtLeast(0)?.seconds
        ?: headers.getDate("Retry-After")?.let { (it.time - System.currentTimeMillis()).coerceAtLeast(0).milliseconds }
    // Keep the status even if a gateway sends HTML, an empty body or a broken stream.
    val detail = try {
        use {
            val body = it.peekBody(16 * 1024L).string().trimStart()
            if (body.startsWith('{') || body.startsWith('[')) {
                Json.parseToJsonElement(body).parseErrorDetail().message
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
    return HttpException(message, code, retryAfter)
}

internal fun modelStreamFailure(cause: Throwable?, response: Response?): Throwable = when {
    cause != null -> cause
    response != null && !response.isSuccessful -> response.modelHttpError()
    else -> IllegalStateException("Model stream failed")
}

fun JsonElement.parseErrorDetail(): HttpException {
    return when (this) {
        is JsonObject -> {
            // 尝试获取常见的错误字段
            val errorFields = listOf("error", "detail", "message", "description")

            // 查找第一个存在的错误字段
            val foundField = errorFields.firstOrNull { this[it] != null }

            if (foundField != null) {
                // 递归解析找到的字段值
                this[foundField]!!.parseErrorDetail()
            } else {
                // 如果没有找到任何错误字段，序列化整个对象
                HttpException(Json.encodeToString(JsonElement.serializer(), this))
            }
        }

        is JsonArray -> {
            if (this.isEmpty()) {
                HttpException("Unknown error: Empty JSON array")
            } else {
                // 递归解析数组的第一个元素
                this.first().parseErrorDetail()
            }
        }

        is JsonPrimitive -> {
            // 对于基本类型，直接使用其内容
            HttpException(this.jsonPrimitive.content)
        }

        else -> {
            // 其他情况，序列化整个元素
            HttpException(Json.encodeToString(JsonElement.serializer(), this))
        }
    }
}
