package io.github.droidmcp.mcp

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SchemaTest {
    @Test fun objectsAreClosedAndRequiredIsOnlyEmittedWhenUsed() {
        val open = Schema.obj("a" to Schema.str("A"))
        assertEquals("object", open["type"]!!.jsonPrimitive.content)
        assertFalse(open.containsKey("required"))
        assertEquals("false", open["additionalProperties"]!!.jsonPrimitive.content)

        val required = Schema.obj("a" to Schema.str("A"), required = listOf("a"))
        assertEquals("a", required["required"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test fun propertyTypesAreDeclared() {
        val schema = Schema.obj(
            "s" to Schema.str("S"),
            "n" to Schema.int("N"),
            "b" to Schema.bool("B"),
        )
        val props = schema["properties"]!!.jsonObject
        assertEquals("string", props["s"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("integer", props["n"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("boolean", props["b"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun enumsAreEmitted() {
        val schema = Schema.obj("mode" to Schema.str("Mode", listOf("replace", "append")))
        val enum = schema["properties"]!!.jsonObject["mode"]!!.jsonObject["enum"]!!.jsonArray
        assertEquals(2, enum.size)
        assertEquals("replace", enum[0].jsonPrimitive.content)
        assertEquals("append", enum[1].jsonPrimitive.content)
    }
}
