package com.example

import com.example.core.model.AiMessage
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import com.example.core.model.FileType
import com.example.data.ai.LlmEvent
import com.example.data.ai.ProviderLlmClient
import com.example.feature.blockbench.BlockbenchAssetChecker
import com.example.feature.editor.DeltaUndoStack
import com.example.feature.editor.EditorDiffHelper
import com.example.feature.editor.EditorOperations
import com.example.feature.editor.LazyJsonTreeHelper
import com.example.feature.editor.LineEditDelta
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class StudioFeatureUnitTests {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun fakeOkHttp(statusCode: Int, contentType: String, body: String): OkHttpClient {
        val interceptor = Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(statusCode)
                .message(if (statusCode in 200..299) "OK" else "Error")
                .header("Content-Type", contentType)
                .body(body.toResponseBody(contentType.toMediaType()))
                .build()
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    @Test
    fun `blockbench asset checker returns correct mime types`() {
        assertEquals("text/html", BlockbenchAssetChecker.mimeTypeForUrl("https://appassets.androidplatform.net/assets/blockbench/index.html"))
        assertEquals("application/javascript", BlockbenchAssetChecker.mimeTypeForUrl("app.js"))
        assertEquals("text/css", BlockbenchAssetChecker.mimeTypeForUrl("styles.css"))
        assertEquals("application/json", BlockbenchAssetChecker.mimeTypeForUrl("titan.bbmodel"))
        assertEquals("image/png", BlockbenchAssetChecker.mimeTypeForUrl("texture.png"))
        assertEquals("application/wasm", BlockbenchAssetChecker.mimeTypeForUrl("draco.wasm"))
    }

    @Test
    fun `llm client testConnection succeeds and records diagnostics without exposing key`() = runTest {
        val client = ProviderLlmClient(
            okHttpClient = fakeOkHttp(
                200,
                "application/json",
                """{"choices":[{"message":{"content":"OK"}}],"usage":{"total_tokens":12}}"""
            ),
            json = json
        )
        val profile = AiProviderProfile(
            id = "openai",
            name = "OpenAI",
            providerType = AiProviderType.OPENAI,
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o-mini"
        )
        val res = client.testConnection(profile, "sk-secret-key-12345")
        assertTrue(res.isSuccess)
        val diag = client.diagnosticsFlow.value
        assertNotNull(diag)
        assertTrue(diag!!.success)
        assertEquals(200, diag.httpStatus)
        assertFalse(diag.endpointUrl.contains("sk-secret"))
    }

    @Test
    fun `llm client surfaces readable errors on 401 404 and 429`() = runTest {
        val profile = AiProviderProfile(
            id = "gemini",
            name = "Gemini",
            providerType = AiProviderType.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelId = "gemini-2.5-flash"
        )
        listOf(401 to "Authentication failed", 404 to "not found", 429 to "Rate limit").forEach { (code, snippet) ->
            val client = ProviderLlmClient(
                okHttpClient = fakeOkHttp(code, "application/json", """{"error":{"message":"Provider message $code"}}"""),
                json = json
            )
            val events = client.stream(
                profile = profile,
                apiKey = "key-xyz",
                messages = listOf(AiMessage("1", "p", "user", "hi")),
                systemPrompt = "sys"
            ).toList()
            val err = events.filterIsInstance<LlmEvent.Error>().firstOrNull()
            assertNotNull("Expected error event for HTTP $code", err)
            assertTrue("Expected '$snippet' in '${err!!.message}'", err.message.contains(snippet, ignoreCase = true))
        }
    }

    @Test
    fun `llm client accumulates OpenAI SSE tool_calls and Anthropic SSE tool_use`() = runTest {
        val openAiSse = """
            data: {"choices":[{"delta":{"content":"Working..."}}]}
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"read_file","arguments":"{\"path\":"}}]}}]}
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"manifest.json\"}"}}]}}]}
            data: {"usage":{"total_tokens":55}}
            data: [DONE]
        """.trimIndent()

        val openAiClient = ProviderLlmClient(fakeOkHttp(200, "text/event-stream", openAiSse), json)
        val openAiEvents = openAiClient.stream(
            profile = AiProviderProfile("oai", "OpenAI", AiProviderType.OPENAI, "https://api.openai.com/v1", "gpt-4o-mini"),
            apiKey = "sk-test",
            messages = listOf(AiMessage("1", "p", "user", "inspect")),
            systemPrompt = "sys"
        ).toList()

        assertTrue(openAiEvents.filterIsInstance<LlmEvent.Token>().any { it.text == "Working..." })
        val openAiTool = openAiEvents.filterIsInstance<LlmEvent.ToolCall>().firstOrNull()
        assertNotNull(openAiTool)
        assertEquals("read_file", openAiTool!!.name)
        assertEquals("""{"path":"manifest.json"}""", openAiTool.argsJson)

        val anthropicSse = """
            data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","name":"write_file"}}
            data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"a.js\","}}
            data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"\"content\":\"ok\"}"}}
            data: {"type":"message_delta","usage":{"output_tokens":33}}
        """.trimIndent()

        val claudeClient = ProviderLlmClient(fakeOkHttp(200, "text/event-stream", anthropicSse), json)
        val claudeEvents = claudeClient.stream(
            profile = AiProviderProfile("cl", "Claude", AiProviderType.ANTHROPIC, "https://api.anthropic.com/v1", "claude-3-7-sonnet-latest"),
            apiKey = "sk-ant-test",
            messages = listOf(AiMessage("1", "p", "user", "write")),
            systemPrompt = "sys"
        ).toList()
        val claudeTool = claudeEvents.filterIsInstance<LlmEvent.ToolCall>().firstOrNull()
        assertNotNull(claudeTool)
        assertEquals("write_file", claudeTool!!.name)
        assertTrue(claudeTool.argsJson.contains("\"a.js\""))
    }

    @Test
    fun `llm client parses Gemini functionCall and preserves tool outputs in history`() = runTest {
        val geminiJson = """
            {
              "candidates": [{
                "content": {
                  "parts": [
                    {"text": "Checking files"},
                    {"functionCall": {"name": "validate_project", "args": {"scope": "all"}}}
                  ]
                }
              }],
              "usageMetadata": {"totalTokenCount": 44}
            }
        """.trimIndent()
        val client = ProviderLlmClient(fakeOkHttp(200, "application/json", geminiJson), json)
        val events = client.stream(
            profile = AiProviderProfile("gem", "Gemini", AiProviderType.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash", supportsStreaming = false),
            apiKey = "AIza-test",
            messages = listOf(
                AiMessage("1", "p", "user", "hi"),
                AiMessage("2", "p", "tool", "Tool output here")
            ),
            systemPrompt = "sys"
        ).toList()

        assertTrue(events.filterIsInstance<LlmEvent.ToolCall>().any { it.name == "validate_project" })
        val normalized = client.normalizeConversationForApi(
            listOf(
                AiMessage("1", "p", "user", "hi"),
                AiMessage("2", "p", "assistant", "calling tool"),
                AiMessage("3", "p", "tool", "file contents = {}")
            )
        )
        assertTrue(normalized.any { it.first == "user" && it.second.contains("Tool Result") })
    }

    @Test
    fun `editor operations line ops json tools snippets and quick docs work`() {
        val sample = "b\na\nc"
        assertEquals("a\nb\nc" to 0, EditorOperations.moveLineUp(sample, 1))
        assertEquals("a\nb\nc" to 1, EditorOperations.moveLineDown(sample, 0))
        assertEquals("b\nb\na\nc", EditorOperations.duplicateLine(sample, 0))
        assertEquals("a\nb\nc", EditorOperations.sortLines(sample, 0, 2, ascending = true))
        assertEquals("-b;\n-a;\nc", EditorOperations.applyPrefixSuffixBlock(sample, 0, 1, "-", ";"))
        assertEquals("// b\n// a\nc", EditorOperations.toggleCommentLine(sample, 0, 1, FileType.SCRIPT))

        val rawJson = """{"z": 1, "a": {"items": [10, 20, 30]}}"""
        val jp = EditorOperations.evaluateJsonPath(rawJson, "$.a.items[1]").getOrThrow()
        assertEquals("20", jp)

        val sorted = EditorOperations.sortJsonKeys(rawJson).getOrThrow()
        assertTrue(sorted.indexOf("\"a\"") < sorted.indexOf("\"z\""))
        assertEquals("""{"z":1,"a":{"items":[10,20,30]}}""", EditorOperations.minifyJson(rawJson).getOrThrow())

        val (expanded, cursor) = EditorOperations.expandSnippetTabStops("world.afterEvents.\${1:itemUse}.subscribe((ev) => {\n  \$0\n});")
        assertTrue(expanded.contains("itemUse"))
        assertNotNull(cursor)
        assertNotNull(EditorOperations.lookupQuickDoc("system.runInterval"))
    }

    @Test
    fun `editor diff helper supports partial hunk accept and delta undo stack bounds`() {
        val oldText = "l1\nl2\nl3\nl4\nl5\nl6\nl7\nl8\nl9"
        val newText = "l1\nl2_mod\nl3\nl4\nl5\nl6\nl7\nl8_mod\nl9"
        val pending = EditorDiffHelper.buildPendingDiff("a.js", "AI", oldText, newText)
        assertEquals(2, pending.hunks.size)

        val onlyFirst = pending.copy(selectedHunkIds = setOf(pending.hunks.first().id))
        val applied = EditorDiffHelper.applySelectedHunks(onlyFirst)
        assertTrue(applied.contains("l2_mod"))
        assertTrue(applied.contains("l8\nl9"))
        assertFalse(applied.contains("l8_mod"))

        val stack = DeltaUndoStack(maxOps = 3, maxTotalChars = 10_000)
        for (i in 0 until 5) {
            stack.record(LineEditDelta(i, "old$i", "new$i", LineEditDelta.Kind.REPLACE))
        }
        var popped = 0
        while (stack.popUndo() != null) popped++
        assertEquals(3, popped)
    }

    @Test
    fun `lazy json tree helper expands selectively and filters by search`() {
        val el = LazyJsonTreeHelper.parseRoot("""{"format_version":"1.21.0","header":{"name":"Titan","uuid":"abc"}}""").getOrThrow()
        val collapsed = LazyJsonTreeHelper.flattenVisible(el, expandedPaths = setOf("$"))
        assertTrue(collapsed.any { it.keyLabel == "header" })
        assertFalse(collapsed.any { it.keyLabel == "uuid" })

        val expanded = LazyJsonTreeHelper.flattenVisible(el, expandedPaths = setOf("$", "$.header"))
        assertTrue(expanded.any { it.keyLabel == "uuid" })

        val searched = LazyJsonTreeHelper.flattenVisible(el, expandedPaths = emptySet(), searchQuery = "Titan")
        assertTrue(searched.any { it.keyLabel == "name" && it.rawScalar == "Titan" })
    }
}
