package io.github.droidmcp.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditFormatTest {
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test fun typedTextIsLoggedAsALengthOnly() {
        val line = auditArgs("type_text", args("""{"text":"password123","mode":"replace"}"""))
        assertEquals("text=<11 chars>, mode=\"replace\"", line)
        assertFalse(line.contains("password123"))
    }

    @Test fun quotedAndEscapedTextCountsCharactersNotEscapes() {
        val line = auditArgs("type_text", args("""{"text":"he said \"hi\""}"""))
        assertEquals("text=<12 chars>", line)
    }

    @Test fun textIsNotHiddenForOtherTools() {
        val line = auditArgs("open_url", args("""{"url":"https://example.com"}"""))
        assertEquals("url=\"https://example.com\"", line)
    }

    @Test fun longValuesAreTruncatedButKeepTheKey() {
        val value = "x".repeat(200)
        val line = auditArgs("shell", args("""{"command":"$value"}"""))
        assertTrue(line.startsWith("command=\""))
        assertEquals(80, line.removePrefix("command=").length)
    }

    @Test fun argumentsKeepTheirOrder() {
        assertEquals(
            "ref=\"e12\", x=5, y=6",
            auditArgs("tap", args("""{"ref":"e12","x":5,"y":6}""")),
        )
    }

    @Test fun aCallWithoutArgumentsGetsAnEmptyList() {
        assertEquals("", auditArgs("device_info", JsonObject(emptyMap())))
    }
}
