package io.github.droidmcp.mcp

import io.github.droidmcp.tools.parsePoints
import io.github.droidmcp.tools.tapCancelledMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.net.HttpURLConnection
import java.net.URL

class McpTest {
    private val echo = ToolDef(
        "echo", "Echo", "Echoes text",
        Schema.obj("text" to Schema.str("text"), required = listOf("text")),
        readOnly = true,
    ) { c -> ToolResult.text("echo: " + c.requireString("text")) }

    private val failing = ToolDef("fail", "Fail", "Always fails", Schema.obj()) { throw ToolError("nope") }
    private val crashing = ToolDef("crash", "Crash", "Throws a non-tool exception", Schema.obj()) { throw IllegalStateException("boom") }
    private val denied = ToolDef("danger", "Danger", "Gated", Schema.obj(), sensitive = true) { ToolResult.text("ran") }

    private val batchStarted = CompletableDeferred<Unit>()
    private val releaseFirstTap = CompletableDeferred<Unit>()
    @Volatile private var batchApplied = 0

    private val batch = ToolDef(
        "batch", "Batch", "Cancellable batch",
        Schema.obj("points" to Schema.str("points"), required = listOf("points")),
    ) { c ->
        val points = parsePoints(c.requireString("points"))
        var count = 0
        for ((i, p) in points.withIndex()) {
            if (c.isCancelled) throw ToolError(tapCancelledMessage(p.first, p.second, count, points.size))
            count++
            batchApplied = count
            if (i == 0) {
                batchStarted.complete(Unit)
                releaseFirstTap.await()
            }
        }
        ToolResult.text("applied $count")
    }

    private val gate = object : ToolGate {
        val log = mutableListOf<String>()
        override suspend fun authorize(tool: ToolDef, call: ToolCall) = if (tool.sensitive) "denied" else null
        override fun completed(tool: ToolDef, call: ToolCall, result: ToolResult, millis: Long) { log += tool.name }
    }

    private val dispatcher = McpDispatcher("test", "1.0", "instr", { listOf(echo, failing, crashing, denied, batch) }, gate)

    private fun req(s: String) = runBlocking { dispatcher.handle(Json.parseToJsonElement(s)) }

    @Test fun initializeNegotiatesVersion() {
        val r = req("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""")!!
        val result = r["result"]!!.jsonObject
        assertEquals("2025-06-18", result["protocolVersion"]!!.jsonPrimitive.content)
        assertNotNull(result["capabilities"]!!.jsonObject["tools"])
        assertEquals("instr", result["instructions"]!!.jsonPrimitive.content)

        val r2 = req("""{"jsonrpc":"2.0","id":2,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}""")!!
        assertEquals(McpDispatcher.SUPPORTED_VERSIONS.first(), r2["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test fun notificationsGetNoResponse() {
        assertNull(req("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
    }

    @Test fun toolsListHasSchemasAndAnnotations() {
        val tools = req("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""")!!["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(5, tools.size)
        val e = tools[0].jsonObject
        assertEquals("echo", e["name"]!!.jsonPrimitive.content)
        assertEquals("object", e["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(e["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
    }

    @Test fun toolCallSuccessErrorAndDenial() {
        val ok = req("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"echo","arguments":{"text":"hi"}}}""")!!["result"]!!.jsonObject
        assertFalse(ok["isError"]!!.jsonPrimitive.boolean)
        assertEquals("echo: hi", ok["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        val missing = req("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"echo","arguments":{}}}""")!!["result"]!!.jsonObject
        assertTrue(missing["isError"]!!.jsonPrimitive.boolean)

        val fail = req("""{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"fail"}}""")!!["result"]!!.jsonObject
        assertTrue(fail["isError"]!!.jsonPrimitive.boolean)
        assertEquals("nope", fail["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        val deny = req("""{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"danger"}}""")!!["result"]!!.jsonObject
        assertTrue(deny["isError"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("echo", "echo", "fail", "danger"), gate.log)
    }

    @Test fun unknownToolAndMethodAreProtocolErrors() {
        val r = req("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"nope"}}""")!!
        assertEquals(McpDispatcher.INVALID_PARAMS, r["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        val m = req("""{"jsonrpc":"2.0","id":9,"method":"sampling/whatever"}""")!!
        assertEquals(McpDispatcher.METHOD_NOT_FOUND, m["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun batchesAreSupported() = runBlocking {
        val body = Json.parseToJsonElement("""[{"jsonrpc":"2.0","id":1,"method":"ping"},{"jsonrpc":"2.0","method":"notifications/initialized"}]""")
        val r = dispatcher.handleBody(body) as JsonArray
        assertEquals(1, r.size)
    }

    @Test fun anEmptyBatchIsInvalid() = runBlocking {
        val r = dispatcher.handleBody(JsonArray(emptyList()))!!
        assertEquals(McpDispatcher.INVALID_REQUEST, r.jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun aBatchOfOnlyNotificationsHasNoResponse() = runBlocking {
        val body = Json.parseToJsonElement("""[{"jsonrpc":"2.0","method":"notifications/initialized"}]""")
        assertNull(dispatcher.handleBody(body))
    }

    @Test fun initializeWithoutParamsFallsBackToTheNewestVersion() {
        val r = req("""{"jsonrpc":"2.0","id":10,"method":"initialize"}""")!!
        assertEquals(McpDispatcher.SUPPORTED_VERSIONS.first(), r["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test fun resourcesAndPromptsAreEmptyRatherThanUnknown() {
        listOf("resources/list", "resources/templates/list", "prompts/list").forEachIndexed { i, method ->
            val r = req("""{"jsonrpc":"2.0","id":${20 + i},"method":"$method"}""")!!
            assertTrue("$method: ${r}", r["result"] != null)
            assertNull(r["error"])
        }
    }

    @Test fun paramsThatAreNotAnObjectAreRejectedLikeMissingOnes() {
        val r = req("""{"jsonrpc":"2.0","id":30,"method":"tools/call","params":[1,2]}""")!!
        assertEquals(McpDispatcher.INVALID_PARAMS, r["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun anUnexpectedExceptionBecomesAToolErrorResult() {
        val r = req("""{"jsonrpc":"2.0","id":31,"method":"tools/call","params":{"name":"crash"}}""")!!["result"]!!.jsonObject
        assertTrue(r["isError"]!!.jsonPrimitive.boolean)
        assertTrue(r["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("boom"))
    }

    // ---- HTTP transport -----------------------------------------------------------------------

    private lateinit var server: McpHttpServer
    private var port = 0
    private var now = 0L
    private val sessions = SessionStore(ttlMs = 1000, max = 64) { now }

    class Resp(val code: Int, val body: String, val headers: Map<String, List<String>>) {
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    }

    private fun send(method: String, body: String?, token: String?, headers: Map<String, String>): Resp {
        val c = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json, text/event-stream")
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        return Resp(code, text, c.headerFields.filterKeys { it != null })
    }

    @Before fun startServer() {
        System.setProperty("sun.net.http.allowRestrictedHeaders", "true") // lets the test send Origin
        port = ServerSocket(0).use { it.localPort }
        server = McpHttpServer("127.0.0.1", port, { "secret-token" }, dispatcher, sessions)
        server.start()
    }

    @After fun stopServer() = server.stop()

    private fun post(body: String, token: String? = "secret-token", headers: Map<String, String> = emptyMap()) =
        send("POST", body, token, headers)

    @Test fun httpRequiresToken() {
        assertEquals(401, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = null).code)
        assertEquals(401, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "wrong").code)
    }

    @Test fun httpFullSessionFlow() {
        val init = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
        assertEquals(200, init.code)
        val session = init.header("Mcp-Session-Id")!!
        val s = mapOf("Mcp-Session-Id" to session)

        assertEquals(202, post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", headers = s).code)

        val call = post("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"echo","arguments":{"text":"x"}}}""", headers = s)
        assertEquals(200, call.code)
        val json = Json.parseToJsonElement(call.body) as JsonObject
        assertEquals("echo: x", json["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        assertEquals(404, post("""{"jsonrpc":"2.0","id":3,"method":"ping"}""", headers = mapOf("Mcp-Session-Id" to "bogus")).code)
        assertEquals(400, post("not json").code)
    }

    @Test fun httpSessionExpiresAfterIdle() {
        val init = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
        val s = mapOf("Mcp-Session-Id" to init.header("Mcp-Session-Id")!!)
        assertEquals(200, post("""{"jsonrpc":"2.0","id":2,"method":"ping"}""", headers = s).code)
        now = 1001 // past the store's TTL, without any use in between
        assertEquals(404, post("""{"jsonrpc":"2.0","id":3,"method":"ping"}""", headers = s).code)
    }

    @Test fun httpDeleteEndsTheSession() {
        val init = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
        val s = mapOf("Mcp-Session-Id" to init.header("Mcp-Session-Id")!!)
        assertEquals(200, send("DELETE", null, "secret-token", s).code)
        assertEquals(404, post("""{"jsonrpc":"2.0","id":2,"method":"ping"}""", headers = s).code)
    }

    @Test fun aCancelledNotificationStopsTheBatchBeforeTheNextTap() = runBlocking {
        val session = SessionState()
        val call = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":40,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2;3,3"}}}""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handle(call, session) }
        batchStarted.await()
        assertNull(
            dispatcher.handle(
                Json.parseToJsonElement(
                    """{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":40,"reason":"stop"}}""",
                ),
                session,
            ),
        )
        releaseFirstTap.complete(Unit)
        val result = running.await()!!["result"]!!.jsonObject
        assertTrue(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Tap batch cancelled before point 2,2 after 1 of 3 taps were applied.",
            result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertEquals(1, batchApplied)
    }

    @Test fun aCancellationWithAWrongJsonRpcVersionIsIgnored() = runBlocking {
        val session = SessionState()
        val call = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":42,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2;3,3"}}}""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handle(call, session) }
        batchStarted.await()
        dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"1.0","method":"notifications/cancelled","params":{"requestId":42}}""",
            ),
            session,
        )
        releaseFirstTap.complete(Unit)
        val result = running.await()!!["result"]!!.jsonObject
        assertFalse(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals(3, batchApplied)
    }

    @Test fun aSessionlessCallIsNotCancelledByANotification() = runBlocking {
        val call = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":43,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2;3,3"}}}""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handle(call) }
        batchStarted.await()
        dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":43}}""",
            ),
        )
        releaseFirstTap.complete(Unit)
        val result = running.await()!!["result"]!!.jsonObject
        assertFalse(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals(3, batchApplied)
    }

    @Test fun aDuplicateInFlightRequestIdInTheSameSessionIsRejected() = runBlocking {
        val session = SessionState()
        val first = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":44,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2"}}}""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handle(first, session) }
        batchStarted.await()
        val duplicate = dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","id":44.0,"method":"tools/call","params":{"name":"batch","arguments":{"points":"3,3"}}}""",
            ),
            session,
        )!!
        assertEquals(McpDispatcher.INVALID_REQUEST, duplicate["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        @Suppress("UNUSED_VARIABLE")
        val ignored = dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":44}}""",
            ),
            session,
        )
        releaseFirstTap.complete(Unit)
        running.await()
        assertEquals(1, batchApplied)
    }

    @Test fun aCancelledCallRefusesSubmission() {
        val call = ToolCall("batch", JsonObject(emptyMap()))
        assertEquals(42, call.ifActive { 42 })
        call.cancel()
        assertTrue(call.isCancelled)
        assertNull(call.ifActive { 42 })
    }

    @Test fun hugeNumericRequestIdsProduceBoundedKeys() {
        val huge = requestIdKey(Json.parseToJsonElement("1e100000000"))
        assertTrue("key too long: ${huge.length}", huge.length < 64)
        assertEquals(requestIdKey(Json.parseToJsonElement("100000")), requestIdKey(Json.parseToJsonElement("1e5")))
        assertEquals(requestIdKey(Json.parseToJsonElement("1")), requestIdKey(Json.parseToJsonElement("1.0")))
        assertFalse(requestIdKey(Json.parseToJsonElement("1")) == requestIdKey(Json.parseToJsonElement("\"1\"")))
        val longA = Json.parseToJsonElement("1234567890123456789012345678901234567890123456789012345678901234567890")
        val longB = Json.parseToJsonElement("1234567890123456789012345678901234567890123456789012345678901234567891")
        assertFalse(requestIdKey(longA) == requestIdKey(longB))
        // Number parser/overflow safety: scale-boundary literals must not throw or abort a batch.
        assertEquals(requestIdKey(Json.parseToJsonElement("1000e2147483646")), requestIdKey(Json.parseToJsonElement("1e2147483649")))
        assertEquals("n:1E5", requestIdKey(Json.parseToJsonElement("100000")))
        assertEquals("n:1E0", requestIdKey(Json.parseToJsonElement("1.0")))
        assertEquals("n:0", requestIdKey(Json.parseToJsonElement("-0.0")))
        assertEquals(
            requestIdKey(Json.parseToJsonElement("1e-9223372036854775808")),
            requestIdKey(Json.parseToJsonElement("0.1e-9223372036854775807")),
        )
        assertEquals("n:0", requestIdKey(Json.parseToJsonElement("0e9223372036854775808")))
        assertEquals(
            requestIdKey(Json.parseToJsonElement("1.00e-9223372036854775807")),
            requestIdKey(Json.parseToJsonElement("1e-9223372036854775807")),
        )
    }

    @Test fun overflowingExponentIdsCancelAcrossSpellingsAndInsideABatch() = runBlocking {
        val session = SessionState()
        val call = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":1e2147483649,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2"}}}""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handle(call, session) }
        batchStarted.await()
        dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":1000e2147483646}}""",
            ),
            session,
        )
        releaseFirstTap.complete(Unit)
        val result = running.await()!!["result"]!!.jsonObject
        assertTrue(result["isError"]!!.jsonPrimitive.boolean)

        val batch = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":1000e2147483646}},{"jsonrpc":"2.0","id":88,"method":"tools/call","params":{"name":"echo","arguments":{"text":"z"}}}]""",
        )
        val answers = dispatcher.handleBody(batch, session) as JsonArray
        assertEquals(1, answers.size)
        assertFalse(answers[0].jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
    }

    @Test fun aBatchCancelAfterItsOwnCallStopsItBeforeItStarts() = runBlocking {
        val session = SessionState()
        val batch = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0","id":85,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2"}}},{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":85}}]""",
        )
        val answers = dispatcher.handleBody(batch, session) as JsonArray
        assertEquals(1, answers.size)
        val result = answers[0].jsonObject["result"]!!.jsonObject
        assertTrue(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Request cancelled before it started",
            result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertEquals(0, batchApplied)
    }

    @Test fun aBatchCancelBeforeItsOwnCallLeavesTheCallRunning() = runBlocking {
        val session = SessionState()
        val batch = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":86}},{"jsonrpc":"2.0","id":86,"method":"tools/call","params":{"name":"echo","arguments":{"text":"x"}}}]""",
        )
        val answers = dispatcher.handleBody(batch, session) as JsonArray
        assertEquals(1, answers.size)
        val result = answers[0].jsonObject["result"]!!.jsonObject
        assertFalse(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals("echo: x", result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test fun anIdlessMessageWithoutMethodStillGetsAnErrorInABatch() = runBlocking {
        val session = SessionState()
        val batch = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0"},{"jsonrpc":"2.0","id":87,"method":"tools/call","params":{"name":"echo","arguments":{"text":"y"}}}]""",
        )
        val answers = dispatcher.handleBody(batch, session) as JsonArray
        assertEquals(2, answers.size)
        assertEquals(McpDispatcher.INVALID_REQUEST, answers[0].jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        assertFalse(answers[1].jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
    }

    @Test fun aMalformedBatchMemberDoesNotLeaveEarlierAdmissions() = runBlocking {
        val session = SessionState()
        val batch = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0","id":90,"method":"tools/call","params":{"name":"echo","arguments":{"text":"x"}}},{"jsonrpc":"2.0","id":91,"method":"tools/call","params":{"name":{},"arguments":{}}}]""",
        )
        val answers = dispatcher.handleBody(batch, session) as JsonArray
        assertEquals(2, answers.size)
        val first = answers[0].jsonObject["result"]!!.jsonObject
        assertFalse(first["isError"]!!.jsonPrimitive.boolean)
        assertEquals("echo: x", first["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertNotNull(answers[1].jsonObject["error"])
        assertFalse(session.hasActiveCalls())
        val retry = dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","id":90,"method":"tools/call","params":{"name":"echo","arguments":{"text":"y"}}}""",
            ),
            session,
        )!!
        assertFalse(retry["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
    }

    @Test fun toolCallCarriesTheSessionKeyButSessionlessCallsDoNot() = runBlocking {
        var seen: String? = "unset"
        val keyTool = ToolDef("key", "Key", "Captures clientKey", Schema.obj()) { c ->
            seen = c.clientKey
            ToolResult.text("ok")
        }
        val d = McpDispatcher("t", "1", "i", { listOf(keyTool) })
        val first = SessionState()
        val second = SessionState()
        assertFalse(first.key == second.key)
        d.handle(
            Json.parseToJsonElement("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"key"}}"""),
            first,
        )
        assertEquals(first.key, seen)
        d.handle(
            Json.parseToJsonElement("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"key"}}"""),
            second,
        )
        assertEquals(second.key, seen)
        d.handle(Json.parseToJsonElement("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"key"}}"""))
        assertNull(seen)
    }

    @Test fun numericRequestIdsAreCanonicalizedForCancellation() = runBlocking {
        val session = SessionState()
        val call = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2;3,3"}}}""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handle(call, session) }
        batchStarted.await()
        dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":1.0}}""",
            ),
            session,
        )
        releaseFirstTap.complete(Unit)
        val result = running.await()!!["result"]!!.jsonObject
        assertTrue(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Tap batch cancelled before point 2,2 after 1 of 3 taps were applied.",
            result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
    }

    @Test fun stringAndNumericRequestIdsDoNotCollide() = runBlocking {
        val session = SessionState()
        val call = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":"1","method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2;3,3"}}}""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handle(call, session) }
        batchStarted.await()
        dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":1}}""",
            ),
            session,
        )
        releaseFirstTap.complete(Unit)
        val result = running.await()!!["result"]!!.jsonObject
        assertFalse(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals(3, batchApplied)
    }

    @Test fun aBatchCancellationNotificationIsAppliedBeforeItsQueuedCallWaits() = runBlocking {
        val session = SessionState()
        val firstCall = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":70,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2"}}}""",
        )
        val first = async(Dispatchers.Default) { dispatcher.handle(firstCall, session) }
        batchStarted.await()
        val batch = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0","id":72,"method":"tools/call","params":{"name":"batch","arguments":{"points":"9,9"}}},{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":70}}]""",
        )
        val second = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.handleBody(batch, session) }
        releaseFirstTap.complete(Unit)
        val firstResult = first.await()!!["result"]!!.jsonObject
        assertTrue(firstResult["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Tap batch cancelled before point 2,2 after 1 of 2 taps were applied.",
            firstResult["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        val answers = second.await() as JsonArray
        assertEquals(1, answers.size)
        assertFalse(answers[0].jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
    }

    @Test fun aCancellationFromAnotherRequestReachesAQueuedBatchMember() = runBlocking {
        val session = SessionState()
        val firstCall = Json.parseToJsonElement(
            """{"jsonrpc":"2.0","id":80,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1"}}}""",
        )
        val first = async(Dispatchers.Default) { dispatcher.handle(firstCall, session) }
        batchStarted.await()
        val batch = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0","id":81,"method":"tools/call","params":{"name":"batch","arguments":{"points":"5,5;6,6"}}}]""",
        )
        val second = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.handleBody(batch, session) }
        dispatcher.handle(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":81}}""",
            ),
            session,
        )
        releaseFirstTap.complete(Unit)
        val firstResult = first.await()!!["result"]!!.jsonObject
        assertFalse(firstResult["isError"]!!.jsonPrimitive.boolean)
        val answers = second.await() as JsonArray
        val member = answers[0].jsonObject["result"]!!.jsonObject
        assertTrue(member["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Request cancelled before it started",
            member["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
    }

    @Test fun closingASessionStopsRemainingElementsOfAnAcceptedBatch() = runBlocking {
        val session = SessionState()
        val body = Json.parseToJsonElement(
            """[{"jsonrpc":"2.0","id":60,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2;3,3"}}},{"jsonrpc":"2.0","id":61,"method":"tools/call","params":{"name":"batch","arguments":{"points":"4,4"}}}]""",
        )
        val running = async(Dispatchers.Default) { dispatcher.handleBody(body, session) }
        batchStarted.await()
        session.close()
        releaseFirstTap.complete(Unit)
        val answers = running.await() as JsonArray
        assertEquals(2, answers.size)
        val first = answers[0].jsonObject["result"]!!.jsonObject
        assertTrue(first["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Tap batch cancelled before point 2,2 after 1 of 3 taps were applied.",
            first["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        val second = answers[1].jsonObject["result"]!!.jsonObject
        assertTrue(second["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Request cancelled before it started",
            second["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertEquals(1, batchApplied)
    }

    @Test fun httpDeleteCancelsTheSessionsInFlightBatch() = runBlocking {
        val init = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
        val headers = mapOf("Mcp-Session-Id" to init.header("Mcp-Session-Id")!!)
        val responseBody = CompletableDeferred<String>()
        val worker = launch(Dispatchers.IO) {
            val r = post(
                """{"jsonrpc":"2.0","id":41,"method":"tools/call","params":{"name":"batch","arguments":{"points":"1,1;2,2"}}}""",
                headers = headers,
            )
            responseBody.complete(r.body)
        }
        batchStarted.await()
        assertEquals(200, send("DELETE", null, "secret-token", headers).code)
        releaseFirstTap.complete(Unit)
        val parsed = Json.parseToJsonElement(responseBody.await()) as JsonObject
        worker.join()
        val result = parsed["result"]!!.jsonObject
        assertTrue(result["isError"]!!.jsonPrimitive.boolean)
        assertEquals(
            "Tap batch cancelled before point 2,2 after 1 of 2 taps were applied.",
            result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertEquals(1, batchApplied)
    }

    @Test fun httpRejectsForeignOriginAndGet() {
        assertEquals(403, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", headers = mapOf("Origin" to "https://evil.example")).code)
        assertEquals(200, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", headers = mapOf("Origin" to "http://localhost:6274")).code)
        assertEquals(405, send("GET", null, "secret-token", emptyMap()).code)
    }
}
