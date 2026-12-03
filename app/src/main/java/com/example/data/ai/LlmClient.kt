package com.example.data.ai

import com.example.core.model.AiDiagnosticsState
import com.example.core.model.AiMessage
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

data class ToolSpec(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject
)

sealed interface LlmEvent {
    data class Token(val text: String) : LlmEvent
    data class ToolCall(val name: String, val argsJson: String) : LlmEvent
    data class Usage(val totalTokens: Int, val estimatedCostUsd: Double) : LlmEvent
    data class Error(val message: String) : LlmEvent
    data object Done : LlmEvent
}

@Singleton
class ProviderLlmClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    private val _diagnostics = MutableStateFlow<AiDiagnosticsState?>(null)
    val diagnosticsFlow: StateFlow<AiDiagnosticsState?> = _diagnostics.asStateFlow()

    fun stream(
        profile: AiProviderProfile,
        apiKey: String,
        messages: List<AiMessage>,
        systemPrompt: String,
        tools: List<ToolSpec> = emptyList()
    ): Flow<LlmEvent> = callbackFlow {
        if (apiKey.isBlank() && profile.providerType != AiProviderType.CUSTOM) {
            val msg = "API key is missing for '${profile.name}'. Add an API key to use AI."
            recordDiag(profile, "", null, 0L, false, msg)
            trySend(LlmEvent.Error(msg))
            trySend(LlmEvent.Done)
            close()
            return@callbackFlow
        }

        val effectiveTools = if (profile.supportsTools) tools else emptyList()
        val useStreaming = profile.supportsStreaming
        val maxRetries = 1
        var attempt = 0
        var succeeded = false

        while (attempt <= maxRetries && !succeeded) {
            val startMs = System.currentTimeMillis()
            val request = try {
                buildRequest(profile, apiKey, messages, systemPrompt, effectiveTools, stream = useStreaming)
            } catch (t: Throwable) {
                val errMsg = "Invalid endpoint URL '${profile.baseUrl}': ${t.message}"
                recordDiag(profile, profile.baseUrl, null, 0L, false, errMsg)
                trySend(LlmEvent.Error(errMsg))
                break
            }

            val sanitizedUrl = sanitizeUrl(request.url.toString())
            try {
                val call = okHttpClient.newCall(request)
                call.execute().use { response ->
                    val latency = System.currentTimeMillis() - startMs

                    if (response.code == 429 || response.code >= 500) {
                        val errBody = response.body?.string()?.take(500).orEmpty()
                        if (attempt < maxRetries) {
                            attempt++
                            delay(800L * attempt)
                            return@use
                        }
                        val human = formatHttpError(response.code, errBody, profile)
                        recordDiag(profile, sanitizedUrl, response.code, latency, false, human)
                        trySend(LlmEvent.Error(human))
                        succeeded = false
                        attempt = maxRetries + 1
                        return@use
                    }

                    if (!response.isSuccessful) {
                        val errBody = response.body?.string()?.take(500).orEmpty()
                        val human = formatHttpError(response.code, errBody, profile)
                        recordDiag(profile, sanitizedUrl, response.code, latency, false, human)
                        trySend(LlmEvent.Error(human))
                        attempt = maxRetries + 1
                        return@use
                    }

                    val body = response.body ?: throw IOException("Empty response body")
                    val contentType = response.header("Content-Type").orEmpty().lowercase()
                    var totalChars = 0
                    var reportedTokens: Int? = null
                    var sawError = false
                    val toolAccumulators = mutableMapOf<Int, Pair<StringBuilder, StringBuilder>>()
                    val anthropicToolBlocks = mutableMapOf<Int, Pair<String, StringBuilder>>()

                    if (!useStreaming || (contentType.contains("application/json") && !contentType.contains("event-stream"))) {
                        val raw = body.string()
                        parseNonStreamingBody(profile.providerType, raw) { event ->
                            when (event) {
                                is LlmEvent.Token -> totalChars += event.text.length
                                is LlmEvent.Usage -> reportedTokens = event.totalTokens
                                is LlmEvent.Error -> sawError = true
                                else -> Unit
                            }
                            trySend(event)
                        }
                    } else {
                        val reader = BufferedReader(body.charStream())
                        reader.use { br ->
                            while (true) {
                                val line = br.readLine() ?: break
                                val trimmed = line.trim()
                                if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                                if (trimmed.startsWith("data:")) {
                                    val data = trimmed.removePrefix("data:").trim()
                                    if (data == "[DONE]" || data.isEmpty()) continue
                                    parseSseChunk(
                                        providerType = profile.providerType,
                                        data = data,
                                        openAiToolAcc = toolAccumulators,
                                        anthropicToolAcc = anthropicToolBlocks
                                    ) { event ->
                                        when (event) {
                                            is LlmEvent.Token -> totalChars += event.text.length
                                            is LlmEvent.Usage -> reportedTokens = event.totalTokens
                                            is LlmEvent.Error -> sawError = true
                                            else -> Unit
                                        }
                                        trySend(event)
                                    }
                                } else if (trimmed.startsWith("{")) {
                                    // Some proxies return plain JSON error even when streaming was requested
                                    parseNonStreamingBody(profile.providerType, trimmed) { event ->
                                        if (event is LlmEvent.Token) totalChars += event.text.length
                                        if (event is LlmEvent.Error) sawError = true
                                        trySend(event)
                                    }
                                }
                            }
                        }
                    }

                    // Flush accumulated tool calls from OpenAI & Anthropic streams
                    toolAccumulators.values.forEach { (nameSb, argsSb) ->
                        if (nameSb.isNotEmpty()) {
                            trySend(LlmEvent.ToolCall(nameSb.toString(), argsSb.toString().ifBlank { "{}" }))
                        }
                    }
                    anthropicToolBlocks.values.forEach { (name, argsSb) ->
                        if (name.isNotEmpty()) {
                            trySend(LlmEvent.ToolCall(name, argsSb.toString().ifBlank { "{}" }))
                        }
                    }

                    val finalTokens = reportedTokens ?: ((messages.sumOf { it.content.length } + totalChars) / 4).coerceAtLeast(1)
                    val cost = estimateCostUsd(profile.modelId, finalTokens)
                    trySend(LlmEvent.Usage(finalTokens, cost))
                    recordDiag(
                        profile = profile,
                        endpointUrl = sanitizedUrl,
                        httpStatus = response.code,
                        latencyMs = System.currentTimeMillis() - startMs,
                        success = !sawError,
                        detail = if (sawError) "Provider returned inline error" else "OK ($finalTokens tokens)"
                    )
                    succeeded = true
                }
            } catch (e: IOException) {
                val latency = System.currentTimeMillis() - startMs
                if (attempt < maxRetries && e is SocketTimeoutException) {
                    attempt++
                    delay(700L)
                } else {
                    val human = formatNetworkException(e)
                    recordDiag(profile, sanitizedUrl, null, latency, false, human)
                    trySend(LlmEvent.Error(human))
                    break
                }
            } catch (t: Throwable) {
                val latency = System.currentTimeMillis() - startMs
                val msg = "Unexpected AI client error: ${t.message ?: t::class.simpleName}"
                recordDiag(profile, sanitizedUrl, null, latency, false, msg)
                trySend(LlmEvent.Error(msg))
                break
            }
        }

        trySend(LlmEvent.Done)
        close()
        awaitClose {}
    }.flowOn(Dispatchers.IO)

    suspend fun completeSingleTurn(
        profile: AiProviderProfile,
        apiKey: String,
        prompt: String,
        systemPrompt: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() && profile.providerType != AiProviderType.CUSTOM) {
            return@withContext Result.failure(IllegalStateException("API key is missing for '${profile.name}'"))
        }
        val sb = StringBuilder()
        var err: String? = null
        stream(
            profile = profile.copy(supportsStreaming = false, supportsTools = false),
            apiKey = apiKey,
            messages = listOf(AiMessage("inline", "inline", "user", prompt)),
            systemPrompt = systemPrompt,
            tools = emptyList()
        ).collect { ev ->
            when (ev) {
                is LlmEvent.Token -> sb.append(ev.text)
                is LlmEvent.Error -> err = ev.message
                else -> Unit
            }
        }
        if (err != null && sb.isEmpty()) Result.failure(IllegalStateException(err))
        else Result.success(sb.toString())
    }

    suspend fun testConnection(profile: AiProviderProfile, apiKey: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (apiKey.isBlank() && profile.providerType != AiProviderType.CUSTOM) {
                return@withContext Result.failure(IllegalStateException("Enter an API key before testing."))
            }
            val start = System.currentTimeMillis()
            runCatching {
                val testMsg = listOf(AiMessage("test", "test", "user", "Reply with OK."))
                val request = buildRequest(
                    profile = profile.copy(maxTokens = 32),
                    apiKey = apiKey,
                    messages = testMsg,
                    systemPrompt = "Connection check. Reply with OK.",
                    tools = emptyList(),
                    stream = false
                )
                val sanitized = sanitizeUrl(request.url.toString())
                okHttpClient.newCall(request).execute().use { resp ->
                    val latency = System.currentTimeMillis() - start
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val human = formatHttpError(resp.code, body, profile)
                        recordDiag(profile, sanitized, resp.code, latency, false, human)
                        throw IOException(human)
                    }
                    val parsedText = StringBuilder()
                    var inlineErr: String? = null
                    parseNonStreamingBody(profile.providerType, body) { ev ->
                        if (ev is LlmEvent.Token) parsedText.append(ev.text)
                        if (ev is LlmEvent.Error) inlineErr = ev.message
                    }
                    if (inlineErr != null) {
                        recordDiag(profile, sanitized, resp.code, latency, false, inlineErr!!)
                        throw IOException(inlineErr)
                    }
                    val okMsg = "Connected to ${profile.modelId} (${resp.code} OK in ${latency}ms)"
                    recordDiag(profile, sanitized, resp.code, latency, true, okMsg)
                    okMsg
                }
            }
        }

    suspend fun fetchAvailableModels(profile: AiProviderProfile, apiKey: String): Result<List<String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = profile.baseUrl.trimEnd('/')
                val url = when (profile.providerType) {
                    AiProviderType.GEMINI -> "$base/models"
                    AiProviderType.ANTHROPIC -> "$base/models"
                    AiProviderType.OPENAI, AiProviderType.OPENROUTER, AiProviderType.CUSTOM -> "$base/models"
                }
                val builder = Request.Builder().url(url).get()
                when (profile.providerType) {
                    AiProviderType.GEMINI -> if (apiKey.isNotBlank()) builder.header("x-goog-api-key", apiKey)
                    AiProviderType.ANTHROPIC -> {
                        if (apiKey.isNotBlank()) builder.header("x-api-key", apiKey)
                        builder.header("anthropic-version", "2023-06-01")
                    }
                    AiProviderType.OPENAI, AiProviderType.OPENROUTER, AiProviderType.CUSTOM -> {
                        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
                    }
                }
                okHttpClient.newCall(builder.build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException(formatHttpError(resp.code, body, profile))
                    }
                    val root = json.parseToJsonElement(body).jsonObject
                    val models = mutableListOf<String>()
                    when (profile.providerType) {
                        AiProviderType.GEMINI -> {
                            root["models"]?.jsonArray?.forEach { el ->
                                val rawName = el.jsonObject["name"]?.jsonPrimitive?.content ?: return@forEach
                                models += rawName.removePrefix("models/")
                            }
                        }
                        AiProviderType.ANTHROPIC, AiProviderType.OPENAI, AiProviderType.OPENROUTER, AiProviderType.CUSTOM -> {
                            root["data"]?.jsonArray?.forEach { el ->
                                val id = el.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                                models += id
                            }
                            if (models.isEmpty()) {
                                root["models"]?.jsonArray?.forEach { el ->
                                    val id = el.jsonObject["name"]?.jsonPrimitive?.content
                                        ?: el.jsonObject["id"]?.jsonPrimitive?.content
                                    if (!id.isNullOrBlank()) models += id
                                }
                            }
                        }
                    }
                    models.distinct().sorted()
                }
            }
        }

    private fun buildRequest(
        profile: AiProviderProfile,
        apiKey: String,
        messages: List<AiMessage>,
        systemPrompt: String,
        tools: List<ToolSpec>,
        stream: Boolean
    ): Request {
        val base = profile.baseUrl.trimEnd('/')
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val normalizedHistory = normalizeConversationForApi(messages)

        return when (profile.providerType) {
            AiProviderType.GEMINI -> {
                val action = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
                val url = "$base/models/${profile.modelId}:$action"
                val contents = buildJsonArray {
                    normalizedHistory.forEach { (role, content) ->
                        add(buildJsonObject {
                            put("role", JsonPrimitive(if (role == "assistant") "model" else "user"))
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", JsonPrimitive(content)) }) })
                        })
                    }
                }
                val payload = buildJsonObject {
                    put("systemInstruction", buildJsonObject {
                        put("parts", buildJsonArray { add(buildJsonObject { put("text", JsonPrimitive(systemPrompt)) }) })
                    })
                    put("contents", contents)
                    put("generationConfig", buildJsonObject {
                        put("temperature", JsonPrimitive(profile.temperature))
                        put("maxOutputTokens", JsonPrimitive(profile.maxTokens))
                    })
                    if (tools.isNotEmpty()) {
                        put("tools", buildJsonArray {
                            add(buildJsonObject {
                                put("functionDeclarations", buildJsonArray {
                                    tools.forEach { t ->
                                        add(buildJsonObject {
                                            put("name", JsonPrimitive(t.name))
                                            put("description", JsonPrimitive(t.description))
                                            put("parameters", t.parametersSchema)
                                        })
                                    }
                                })
                            })
                        })
                    }
                }
                Request.Builder()
                    .url(url)
                    .apply { if (apiKey.isNotBlank()) header("x-goog-api-key", apiKey) }
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
            }

            AiProviderType.ANTHROPIC -> {
                val url = "$base/messages"
                val payload = buildJsonObject {
                    put("model", JsonPrimitive(profile.modelId))
                    put("max_tokens", JsonPrimitive(profile.maxTokens))
                    put("temperature", JsonPrimitive(profile.temperature))
                    put("system", JsonPrimitive(systemPrompt))
                    put("stream", JsonPrimitive(stream))
                    put("messages", buildJsonArray {
                        normalizedHistory.forEach { (role, content) ->
                            add(buildJsonObject {
                                put("role", JsonPrimitive(role))
                                put("content", JsonPrimitive(content))
                            })
                        }
                    })
                    if (tools.isNotEmpty()) {
                        put("tools", buildJsonArray {
                            tools.forEach { t ->
                                add(buildJsonObject {
                                    put("name", JsonPrimitive(t.name))
                                    put("description", JsonPrimitive(t.description))
                                    put("input_schema", t.parametersSchema)
                                })
                            }
                        })
                    }
                }
                Request.Builder()
                    .url(url)
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
            }

            AiProviderType.OPENAI, AiProviderType.OPENROUTER, AiProviderType.CUSTOM -> {
                val url = "$base/chat/completions"
                val isReasoningModel = profile.modelId.lowercase().let {
                    it.startsWith("o1") || it.startsWith("o3") || it.startsWith("o4") || it.contains("gpt-5")
                }
                val payload = buildJsonObject {
                    put("model", JsonPrimitive(profile.modelId))
                    if (!isReasoningModel) {
                        put("temperature", JsonPrimitive(profile.temperature))
                        put("max_tokens", JsonPrimitive(profile.maxTokens))
                    } else {
                        put("max_completion_tokens", JsonPrimitive(profile.maxTokens))
                    }
                    put("stream", JsonPrimitive(stream))
                    if (stream && profile.providerType != AiProviderType.CUSTOM) {
                        put("stream_options", buildJsonObject { put("include_usage", JsonPrimitive(true)) })
                    }
                    put("messages", buildJsonArray {
                        add(buildJsonObject {
                            put("role", JsonPrimitive("system"))
                            put("content", JsonPrimitive(systemPrompt))
                        })
                        normalizedHistory.forEach { (role, content) ->
                            add(buildJsonObject {
                                put("role", JsonPrimitive(role))
                                put("content", JsonPrimitive(content))
                            })
                        }
                    })
                    if (tools.isNotEmpty()) {
                        put("tools", buildJsonArray {
                            tools.forEach { t ->
                                add(buildJsonObject {
                                    put("type", JsonPrimitive("function"))
                                    put("function", buildJsonObject {
                                        put("name", JsonPrimitive(t.name))
                                        put("description", JsonPrimitive(t.description))
                                        put("parameters", t.parametersSchema)
                                    })
                                })
                            }
                        })
                    }
                }
                Request.Builder()
                    .url(url)
                    .apply {
                        if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
                        if (profile.providerType == AiProviderType.OPENROUTER) {
                            header("HTTP-Referer", "https://bedrockstudio.app")
                            header("X-Title", "Bedrock Studio")
                        }
                    }
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
            }
        }
    }

    /**
     * Converts room messages (`user`, `assistant`, `tool`) into strict alternating turns
     * compatible with Gemini, Anthropic, and OpenAI chat APIs without dropping tool outputs!
     */
    internal fun normalizeConversationForApi(messages: List<AiMessage>): List<Pair<String, String>> {
        val merged = mutableListOf<Pair<String, String>>()
        for (m in messages) {
            val mappedRole = if (m.role == "assistant") "assistant" else "user"
            val mappedContent = when (m.role) {
                "tool" -> "[Tool Result]\n${m.content}"
                "system" -> "[Context]\n${m.content}"
                else -> m.content
            }.ifBlank { continue }

            val last = merged.lastOrNull()
            if (last != null && last.first == mappedRole) {
                merged[merged.lastIndex] = mappedRole to (last.second + "\n\n" + mappedContent)
            } else {
                merged += mappedRole to mappedContent
            }
        }
        return merged.ifEmpty { listOf("user" to "Hello") }
    }

    internal fun parseNonStreamingBody(
        providerType: AiProviderType,
        raw: String,
        emit: (LlmEvent) -> Unit
    ) {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        if (obj == null) {
            emit(LlmEvent.Error("Malformed non-JSON response: ${raw.take(180)}"))
            return
        }
        extractProviderError(obj)?.let { err ->
            emit(LlmEvent.Error(err))
            return
        }

        when (providerType) {
            AiProviderType.GEMINI -> {
                obj["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.content?.let { reason ->
                    emit(LlmEvent.Error("Prompt blocked by safety filter: $reason"))
                    return
                }
                val candidate = obj["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                val parts = candidate?.get("content")?.jsonObject?.get("parts")?.jsonArray
                parts?.forEach { p ->
                    val po = p.jsonObject
                    val isThought = po["thought"]?.jsonPrimitive?.booleanOrNull == true
                    if (!isThought) {
                        po["text"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                    }
                    po["functionCall"]?.jsonObject?.let { fc ->
                        val name = fc["name"]?.jsonPrimitive?.content ?: return@let
                        val args = fc["args"]?.toString() ?: "{}"
                        emit(LlmEvent.ToolCall(name, args))
                    }
                }
                obj["usageMetadata"]?.jsonObject?.get("totalTokenCount")?.jsonPrimitive?.intOrNull?.let { tok ->
                    emit(LlmEvent.Usage(tok, 0.0))
                }
            }

            AiProviderType.ANTHROPIC -> {
                obj["content"]?.jsonArray?.forEach { el ->
                    val block = el.jsonObject
                    when (block["type"]?.jsonPrimitive?.content) {
                        "text" -> block["text"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                        "tool_use" -> {
                            val name = block["name"]?.jsonPrimitive?.content ?: return@forEach
                            val input = block["input"]?.toString() ?: "{}"
                            emit(LlmEvent.ToolCall(name, input))
                        }
                    }
                }
                obj["usage"]?.jsonObject?.let { u ->
                    val total = (u["input_tokens"]?.jsonPrimitive?.intOrNull ?: 0) +
                        (u["output_tokens"]?.jsonPrimitive?.intOrNull ?: 0)
                    if (total > 0) emit(LlmEvent.Usage(total, 0.0))
                }
            }

            AiProviderType.OPENAI, AiProviderType.OPENROUTER, AiProviderType.CUSTOM -> {
                val msg = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
                msg?.get("content")?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                msg?.get("tool_calls")?.jsonArray?.forEach { tcEl ->
                    val fn = tcEl.jsonObject["function"]?.jsonObject ?: return@forEach
                    val name = fn["name"]?.jsonPrimitive?.content ?: return@forEach
                    val args = fn["arguments"]?.jsonPrimitive?.content ?: "{}"
                    emit(LlmEvent.ToolCall(name, args))
                }
                obj["usage"]?.jsonObject?.get("total_tokens")?.jsonPrimitive?.intOrNull?.let { tok ->
                    emit(LlmEvent.Usage(tok, 0.0))
                }
            }
        }
    }

    internal fun parseSseChunk(
        providerType: AiProviderType,
        data: String,
        openAiToolAcc: MutableMap<Int, Pair<StringBuilder, StringBuilder>>,
        anthropicToolAcc: MutableMap<Int, Pair<String, StringBuilder>>,
        emit: (LlmEvent) -> Unit
    ) {
        val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
        extractProviderError(obj)?.let { err ->
            emit(LlmEvent.Error(err))
            return
        }

        when (providerType) {
            AiProviderType.GEMINI -> {
                obj["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.content?.let { reason ->
                    emit(LlmEvent.Error("Blocked by safety filter: $reason"))
                    return
                }
                val candidate = obj["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                val parts = candidate?.get("content")?.jsonObject?.get("parts")?.jsonArray
                parts?.forEach { p ->
                    val po = p.jsonObject
                    val isThought = po["thought"]?.jsonPrimitive?.booleanOrNull == true
                    if (!isThought) {
                        po["text"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                    }
                    po["functionCall"]?.jsonObject?.let { fc ->
                        val name = fc["name"]?.jsonPrimitive?.content ?: return@let
                        val args = fc["args"]?.toString() ?: "{}"
                        emit(LlmEvent.ToolCall(name, args))
                    }
                }
                obj["usageMetadata"]?.jsonObject?.get("totalTokenCount")?.jsonPrimitive?.intOrNull?.let { tok ->
                    emit(LlmEvent.Usage(tok, 0.0))
                }
            }

            AiProviderType.ANTHROPIC -> {
                when (obj["type"]?.jsonPrimitive?.content) {
                    "content_block_start" -> {
                        val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                        val cb = obj["content_block"]?.jsonObject
                        if (cb?.get("type")?.jsonPrimitive?.content == "tool_use") {
                            val name = cb["name"]?.jsonPrimitive?.content ?: ""
                            if (name.isNotEmpty()) anthropicToolAcc[idx] = name to StringBuilder()
                        }
                    }
                    "content_block_delta" -> {
                        val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                        val delta = obj["delta"]?.jsonObject ?: return
                        when (delta["type"]?.jsonPrimitive?.content) {
                            "text_delta" -> delta["text"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                            "input_json_delta" -> {
                                delta["partial_json"]?.jsonPrimitive?.content?.let { chunk ->
                                    anthropicToolAcc[idx]?.second?.append(chunk)
                                }
                            }
                            else -> delta["text"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                        }
                    }
                    "message_delta" -> {
                        obj["usage"]?.jsonObject?.get("output_tokens")?.jsonPrimitive?.intOrNull?.let { tok ->
                            emit(LlmEvent.Usage(tok, 0.0))
                        }
                    }
                }
            }

            AiProviderType.OPENAI, AiProviderType.OPENROUTER, AiProviderType.CUSTOM -> {
                obj["usage"]?.jsonObject?.get("total_tokens")?.jsonPrimitive?.intOrNull?.let { tok ->
                    emit(LlmEvent.Usage(tok, 0.0))
                }
                val delta = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject ?: return
                delta["content"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                delta["tool_calls"]?.jsonArray?.forEach { tcEl ->
                    val tc = tcEl.jsonObject
                    val index = tc["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val fn = tc["function"]?.jsonObject ?: return@forEach
                    val pair = openAiToolAcc.getOrPut(index) { StringBuilder() to StringBuilder() }
                    fn["name"]?.jsonPrimitive?.content?.let { pair.first.append(it) }
                    fn["arguments"]?.jsonPrimitive?.content?.let { pair.second.append(it) }
                }
            }
        }
    }

    private fun extractProviderError(obj: JsonObject): String? {
        val err = obj["error"]
        if (err is JsonObject) {
            return err["message"]?.jsonPrimitive?.content ?: err.toString()
        }
        if (obj["type"]?.jsonPrimitive?.content == "error") {
            return obj["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content ?: obj.toString()
        }
        return null
    }

    private fun formatHttpError(code: Int, rawBody: String, profile: AiProviderProfile): String {
        val parsedMsg = runCatching {
            val o = json.parseToJsonElement(rawBody).jsonObject
            o["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                ?: o["message"]?.jsonPrimitive?.content
        }.getOrNull()
        val detail = parsedMsg ?: rawBody.take(180).ifBlank { "No details" }
        return when (code) {
            401, 403 -> "Authentication failed (HTTP $code) for ${profile.name}. Check your API key. ($detail)"
            404 -> "Model '${profile.modelId}' or endpoint not found (HTTP 404). ($detail)"
            429 -> "Rate limit or quota exceeded (HTTP 429). Wait or switch model. ($detail)"
            in 500..599 -> "Provider server error (HTTP $code). Retry or check status. ($detail)"
            else -> "HTTP $code from ${profile.providerType.label}: $detail"
        }
    }

    private fun formatNetworkException(e: IOException): String = when (e) {
        is UnknownHostException -> "No internet connection or DNS lookup failed (${e.message})."
        is SocketTimeoutException -> "Request timed out while waiting for AI response."
        is ConnectException -> "Could not connect to AI endpoint (${e.message})."
        is SSLException -> "TLS/HTTPS handshake error (${e.message})."
        else -> "Network error: ${e.message ?: e::class.simpleName}"
    }

    private fun sanitizeUrl(url: String): String =
        url.replace(Regex("([?&])key=[^&]+"), "$1key=***")

    private fun recordDiag(
        profile: AiProviderProfile,
        endpointUrl: String,
        httpStatus: Int?,
        latencyMs: Long,
        success: Boolean,
        detail: String
    ) {
        _diagnostics.value = AiDiagnosticsState(
            providerName = "${profile.name} (${profile.providerType.label})",
            modelId = profile.modelId,
            endpointUrl = endpointUrl,
            httpStatus = httpStatus,
            latencyMs = latencyMs,
            success = success,
            detail = detail,
            timestamp = System.currentTimeMillis()
        )
    }

    private fun estimateCostUsd(modelId: String, totalTokens: Int): Double {
        val lower = modelId.lowercase()
        val perMillion = when {
            lower.contains("flash-lite") || lower.contains("nano") -> 0.08
            lower.contains("flash") -> 0.15
            lower.contains("mini") || lower.contains("haiku") -> 0.25
            lower.contains("sonnet") || lower.contains("gpt-4o") -> 2.50
            lower.contains("opus") || lower.contains("o1") || lower.contains("pro") -> 8.00
            else -> 0.50
        }
        return (totalTokens / 1_000_000.0) * perMillion
    }
}
