package io.github.droidmcp.mcp

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.net.URI
import java.security.MessageDigest

/**
 * MCP "Streamable HTTP" transport (spec 2025-03-26 and later), JSON-response mode:
 *  - POST /mcp   JSON-RPC message(s) -> application/json response, or 202 for notifications
 *  - GET  /mcp   405 (no server-initiated SSE stream; this server never needs one)
 *  - DELETE /mcp ends the session
 * Every /mcp request needs "Authorization: Bearer <token>".
 */
class McpHttpServer(
    private val host: String,
    private val port: Int,
    private val token: () -> String,
    private val dispatcher: McpDispatcher,
    private val sessions: SessionStore = SessionStore(),
    private val log: (String) -> Unit = {},
) {
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private val json = Json { encodeDefaults = true }

    fun start() {
        val server = embeddedServer(CIO, port = port, host = host) {
            routing {
                get("/health") { call.respondText("ok") }
                route("/mcp") {
                    post { if (guard(call)) handlePost(call) }
                    get {
                        if (guard(call)) {
                            call.response.header(HttpHeaders.Allow, "POST, DELETE")
                            call.respond(HttpStatusCode.MethodNotAllowed)
                        }
                    }
                    delete {
                        if (guard(call)) {
                            // Removing the session closes its state, which cancels its active calls.
                            call.request.headers[SESSION_HEADER]?.let { sessions.remove(it) }
                            call.respond(HttpStatusCode.OK)
                        }
                    }
                }
            }
        }
        engine = server
        try {
            server.start(wait = false)
        } catch (e: Exception) {
            // A failed bind leaves Ktor's application and shutdown hook behind unless it is stopped.
            engine = null
            runCatching { server.stop(gracePeriodMillis = 0, timeoutMillis = 500) }
            throw e
        }
        log("MCP server listening on http://$host:$port/mcp")
    }

    fun stop() {
        engine?.stop(gracePeriodMillis = 200, timeoutMillis = 1500)
        engine = null
        sessions.clear()
    }

    /** Origin check (DNS-rebinding protection) + bearer-token auth. */
    private suspend fun guard(call: ApplicationCall): Boolean {
        val origin = call.request.headers[HttpHeaders.Origin]
        if (origin != null && !isLocalOrigin(origin)) {
            call.respondText("Forbidden origin", status = HttpStatusCode.Forbidden)
            return false
        }
        val header = call.request.headers[HttpHeaders.Authorization].orEmpty()
        val presented = header.removePrefix("Bearer ").removePrefix("bearer ").trim()
        if (header.isEmpty() || !constantTimeEquals(presented, token())) {
            call.response.header(HttpHeaders.WWWAuthenticate, "Bearer realm=\"droid-mcp\"")
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized)
            log("Rejected unauthenticated request from ${call.request.local.remoteHost}")
            return false
        }
        return true
    }

    private suspend fun handlePost(call: ApplicationCall) {
        val body = try {
            json.parseToJsonElement(call.receiveText())
        } catch (e: SerializationException) {
            val err = McpDispatcher.error(null, McpDispatcher.PARSE_ERROR, "Parse error")
            call.respondText(err.toString(), ContentType.Application.Json, HttpStatusCode.BadRequest)
            return
        }

        val isInit = dispatcher.isInitialize(body)
        val presentedSession = call.request.headers[SESSION_HEADER]
        var sessionState: SessionState? = null
        if (!isInit && presentedSession != null) {
            sessionState = sessions.acquireLease(presentedSession)
            if (sessionState == null) {
                // Unknown/expired session (e.g. the app restarted): client must re-initialize.
                call.respondText("Session not found", status = HttpStatusCode.NotFound)
                return
            }
        }

        try {
            val response = dispatcher.handleBody(body, sessionState)
            if (isInit && response != null) {
                val newSession = sessions.tryCreate()
                if (newSession == null) {
                    call.respondText("Too many active sessions; retry later", status = HttpStatusCode.ServiceUnavailable)
                    return
                }
                call.response.header(SESSION_HEADER, newSession)
            }
            if (response == null) call.respond(HttpStatusCode.Accepted)
            else call.respondText(response.toString(), ContentType.Application.Json)
        } finally {
            if (sessionState != null && presentedSession != null) {
                sessions.releaseLease(presentedSession, sessionState)
            }
        }
    }

    companion object {
        const val SESSION_HEADER = "Mcp-Session-Id"

        fun isLocalOrigin(origin: String): Boolean = try {
            URI(origin).host?.lowercase() in setOf("localhost", "127.0.0.1", "[::1]", "::1")
        } catch (e: Exception) {
            false
        }

        fun constantTimeEquals(a: String, b: String): Boolean =
            b.isNotEmpty() && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    }
}
