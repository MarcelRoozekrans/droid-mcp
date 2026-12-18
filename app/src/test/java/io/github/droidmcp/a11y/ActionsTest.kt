package io.github.droidmcp.a11y

import io.github.droidmcp.mcp.ToolError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * `shellInputText` builds a command line that reaches `sh -c` as the shell user, so quoting is
 * security relevant: everything it emits must be inert.
 */
class ActionsTest {
    @Test fun quotesAndEncodesSpaces() {
        assertEquals("'hello%sworld'", Actions.shellInputText("hello world"))
        assertEquals("''", Actions.shellInputText(""))
        assertEquals("'plain'", Actions.shellInputText("plain"))
    }

    @Test fun singleQuotesAreClosedAndReopened() {
        assertEquals("'it'\\''s'", Actions.shellInputText("it's"))
        assertEquals("''\\'''", Actions.shellInputText("'"))
    }

    @Test fun shellMetacharactersStayInsideTheQuotes() {
        assertEquals("'\\%'", Actions.shellInputText("%"))
        assertEquals("'\$(reboot)'", Actions.shellInputText("\$(reboot)"))
        assertEquals("'`reboot`'", Actions.shellInputText("`reboot`"))
        assertEquals("'a|b;c&d'", Actions.shellInputText("a|b;c&d"))
        assertEquals("'\"'", Actions.shellInputText("\""))
    }

    @Test fun rejectsAnythingTheShellFallbackCannotType() {
        assertThrows(ToolError::class.java) { Actions.shellInputText("café") }
        assertThrows(ToolError::class.java) { Actions.shellInputText("emoji 😀") }
    }
}
