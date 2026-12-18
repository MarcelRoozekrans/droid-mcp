package io.github.droidmcp.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The argument coercion every tool relies on. */
class ToolCallTest {
    private fun call(json: String) = ToolCall("test", Json.parseToJsonElement(json).jsonObject)

    @Test fun stringRejectsWrongTypesAndTreatsEmptyAsAbsent() {
        assertEquals("hi", call("""{"s":"hi"}""").string("s"))
        assertNull(call("""{"s":""}""").string("s"))
        assertNull(call("""{}""").string("s"))
        assertNull(call("""{"s":null}""").string("s"))
        assertThrows(ToolError::class.java) { call("""{"s":42}""").string("s") }
        assertThrows(ToolError::class.java) { call("""{"s":{"a":1}}""").string("s") }
    }

    @Test fun rawStringKeepsAnEmptyString() {
        assertEquals("", call("""{"s":""}""").rawString("s"))
        assertEquals("x", call("""{"s":"x"}""").rawString("s"))
        assertNull(call("""{}""").rawString("s"))
    }

    @Test fun intAcceptsNumbersAndNumericStringsAndTruncatesFractions() {
        assertEquals(5, call("""{"n":5}""").int("n"))
        assertEquals(5, call("""{"n":"5"}""").int("n"))
        assertEquals(5, call("""{"n":5.9}""").int("n"))
        assertEquals(-3, call("""{"n":-3}""").int("n"))
        assertNull(call("""{}""").int("n"))
        assertThrows(ToolError::class.java) { call("""{"n":"five"}""").int("n") }
        assertThrows(ToolError::class.java) { call("""{"n":true}""").int("n") }
    }

    @Test fun boolAcceptsOnlyBooleanValues() {
        assertEquals(true, call("""{"b":true}""").bool("b"))
        assertEquals(false, call("""{"b":false}""").bool("b"))
        assertEquals(true, call("""{"b":"true"}""").bool("b"))
        assertNull(call("""{}""").bool("b"))
        assertThrows(ToolError::class.java) { call("""{"b":"yes"}""").bool("b") }
        assertThrows(ToolError::class.java) { call("""{"b":1}""").bool("b") }
    }

    @Test fun requireNamesTheMissingArgument() {
        val e = assertThrows(ToolError::class.java) { call("""{}""").requireString("text") }
        assertTrue(e.message!!.contains("'text'"))
        val i = assertThrows(ToolError::class.java) { call("""{}""").requireInt("x") }
        assertTrue(i.message!!.contains("'x'"))
    }
}
