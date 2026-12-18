package io.github.droidmcp.mcp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Transport helpers that don't need a running server. */
class McpHttpServerTest {
    @Test fun localOriginsAreAccepted() {
        assertTrue(McpHttpServer.isLocalOrigin("http://localhost:6274"))
        assertTrue(McpHttpServer.isLocalOrigin("http://LOCALHOST"))
        assertTrue(McpHttpServer.isLocalOrigin("http://127.0.0.1:8765"))
        assertTrue(McpHttpServer.isLocalOrigin("http://[::1]:8765"))
    }

    @Test fun foreignOriginsAreRejected() {
        assertFalse(McpHttpServer.isLocalOrigin("https://evil.example"))
        assertFalse(McpHttpServer.isLocalOrigin("http://127.0.0.1.evil.example:80"))
        assertFalse(McpHttpServer.isLocalOrigin("http://localhost.evil.example"))
        assertFalse(McpHttpServer.isLocalOrigin("not a url"))
        assertFalse(McpHttpServer.isLocalOrigin(""))
    }

    @Test fun tokenComparisonIsExactAndNeverAcceptsAnEmptyToken() {
        assertTrue(McpHttpServer.constantTimeEquals("abc", "abc"))
        assertFalse(McpHttpServer.constantTimeEquals("abc", "abd"))
        assertFalse(McpHttpServer.constantTimeEquals("abc", "abcd"))
        assertFalse(McpHttpServer.constantTimeEquals("", ""))
        assertFalse(McpHttpServer.constantTimeEquals("abc", ""))
    }
}
