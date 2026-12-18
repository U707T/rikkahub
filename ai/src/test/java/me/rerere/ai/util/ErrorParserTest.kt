package me.rerere.ai.util

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrorParserTest {
    private fun parse(json: String) = Json.parseToJsonElement(json).parseErrorDetail()

    @Test
    fun `numeric status in nested error payload is kept`() {
        for (json in listOf(
            """{"error":{"code":520,"message":"origin down"}}""",
            """{"code":520,"message":"origin down"}""",
            """{"error":{"message":"origin down","code":"520"}}""",
        )) {
            val error = parse(json)
            assertEquals("origin down", error.message)
            assertEquals(520, error.statusCode)
        }
    }

    @Test
    fun `non HTTP business codes are not treated as a status`() {
        val error = parse("""{"error":{"code":1211,"message":"quota"}}""")

        assertEquals("quota", error.message)
        assertNull(error.statusCode)
    }

    @Test
    fun `status text fields are ignored and nested codes win over outer ones`() {
        val error = parse("""{"status":"UNAVAILABLE","error":{"code":503,"message":"busy"}}""")

        assertEquals("busy", error.message)
        assertEquals(503, error.statusCode)
    }

    @Test
    fun `objects without a message still produce a status`() {
        val error = parse("""{"error":{"code":522}}""")

        assertEquals(522, error.statusCode)
    }
}
