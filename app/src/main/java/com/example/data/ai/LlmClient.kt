package com.example.data.ai

import com.example.core.model.AiMessage
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import javax.inject.Inject
import javax.inject.Singleton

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

    fun stream(
        profile: AiProviderProfile,
        apiKey: String,
        messages: List<AiMessage>,
        systemPrompt: String,
        tools: List<ToolSpec> = emptyList()
    ): Flow<LlmEvent> = callbackFlow {
        if (apiKey.isBlank() && profile.providerType != AiProviderType.CUSTOM) {
            trySend(LlmEvent.Error("API key is missing for profile '${profile.name}'. Add it in AI Provider Settings."))
            trySend(LlmEvent.Done)
            close()
            return@callbackFlow
        }

        val maxRetries = 2
        var attempt = 0
        var succeeded = false

        while (attempt <= maxRetries && !succeeded) {
            try {
                val request = buildRequest(profile, apiKey, messages, systemPrompt, tools)
                val call = okHttpClient.newCall(request)
                val response = call.execute()

                if (response.code == 429 || response.code >= 500) {
                    val errText = response.body?.string()?.take(240).orEmpty()
                    response.close()
                    if (attempt < maxRetries) {
                        attempt++
                        delay(800L * (1 shl attempt))
                        continue
                    } else {
                        trySend(LlmEvent.Error("Provider returned HTTP ${response.code}: $errText"))
                        break
                    }
                }

                if (!response.isSuccessful) {
                    val errText = response.body?.string()?.take(400).orEmpty()
                    response.close()
                    trySend(LlmEvent.Error("HTTP ${response.code}: $errText"))
                    break
                }

                val body = response.body ?: throw IOException("Empty response body")
                val reader = BufferedReader(body.charStream())
                val toolAccumulators = mutableMapOf<Int, Pair<StringBuilder, StringBuilder>>()
                var totalChars = 0

                reader.use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        if (line.startsWith("data:")) {
                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]" || data.isEmpty()) continue
                            parseSseChunk(profile.providerType, data, toolAccumulators) { event ->
                                if (event is LlmEvent.Token) totalChars += event.text.length
                                trySend(event)
                            }
                        }
                    }
                }

                // Flush accumulated OpenAI-style tool calls
                toolAccumulators.values.forEach { (nameSb, argsSb) ->
                    if (nameSb.isNotEmpty()) {
                        trySend(LlmEvent.ToolCall(nameSb.toString(), argsSb.toString().ifBlank { "{}" }))
                    }
                }

                val approxTokens = ((messages.sumOf { it.content.length } + totalChars) / 4).coerceAtLeast(1)
                val cost = estimateCostUsd(profile.modelId, approxTokens)
                trySend(LlmEvent.Usage(approxTokens, cost))
                succeeded = true
            } catch (e: IOException) {
                if (attempt < maxRetries) {
                    attempt++
                    delay(800L * (1 shl attempt))
                } else {
                    trySend(LlmEvent.Error("Network error: ${e.message}"))
                    break
                }
            } catch (t: Throwable) {
                trySend(LlmEvent.Error("AI client error: ${t.message}"))
                break
            }
        }

        trySend(LlmEvent.Done)
        close()
        awaitClose {}
    }.flowOn(Dispatchers.IO)

    suspend fun testConnection(profile: AiProviderProfile, apiKey: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val testMsg = listOf(AiMessage("test", "test", "user", "Reply with OK."))
                val request = buildRequest(
                    profile.copy(maxTokens = 16),
                    apiKey,
                    testMsg,
                    "You are a connection check.",
                    emptyList(),
                    stream = false
                )
                okHttpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code}: ${resp.body?.string()?.take(200)}")
                    }
                    "Connected to ${profile.modelId} (${resp.code} OK)"
                }
            }
        }

    private fun buildRequest(
        profile: AiProviderProfile,
        apiKey: String,
        messages: List<AiMessage>,
        systemPrompt: String,
        tools: List<ToolSpec>,
        stream: Boolean = true
    ): Request {
        val base = profile.baseUrl.trimEnd('/')
        val jsonMedia = "application/json; charset=utf-8".toMediaType()

        return when (profile.providerType) {
            AiProviderType.GEMINI -> {
                val action = if (stream) "streamGenerateContent?alt=sse&key=$apiKey" else "generateContent?key=$apiKey"
                val url = "$base/models/${profile.modelId}:$action"
                val contents = buildJsonArray {
                    messages.filter { it.role == "user" || it.role == "assistant" }.forEach { m ->
                        add(buildJsonObject {
                            put("role", JsonPrimitive(if (m.role == "assistant") "model" else "user"))
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", JsonPrimitive(m.content)) }) })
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
                Request.Builder().url(url).post(payload.toString().toRequestBody(jsonMedia)).build()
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
                        messages.filter { it.role == "user" || it.role == "assistant" }.forEach { m ->
                            add(buildJsonObject {
                                put("role", JsonPrimitive(m.role))
                                put("content", JsonPrimitive(m.content))
                            })
                        }
                    })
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
                val payload = buildJsonObject {
                    put("model", JsonPrimitive(profile.modelId))
                    put("temperature", JsonPrimitive(profile.temperature))
                    put("max_tokens", JsonPrimitive(profile.maxTokens))
                    put("stream", JsonPrimitive(stream))
                    put("messages", buildJsonArray {
                        add(buildJsonObject {
                            put("role", JsonPrimitive("system"))
                            put("content", JsonPrimitive(systemPrompt))
                        })
                        messages.filter { it.role == "user" || it.role == "assistant" }.forEach { m ->
                            add(buildJsonObject {
                                put("role", JsonPrimitive(m.role))
                                put("content", JsonPrimitive(m.content))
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
                    .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .build()
            }
        }
    }

    private fun parseSseChunk(
        providerType: AiProviderType,
        data: String,
        toolAccumulators: MutableMap<Int, Pair<StringBuilder, StringBuilder>>,
        emit: (LlmEvent) -> Unit
    ) {
        val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
        when (providerType) {
            AiProviderType.GEMINI -> {
                val parts = obj["candidates"]?.jsonArray?.firstOrNull()
                    ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
                parts?.forEach { p ->
                    val po = p.jsonObject
                    po["text"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                    po["functionCall"]?.jsonObject?.let { fc ->
                        val name = fc["name"]?.jsonPrimitive?.content ?: return@let
                        val args = fc["args"]?.toString() ?: "{}"
                        emit(LlmEvent.ToolCall(name, args))
                    }
                }
            }

            AiProviderType.ANTHROPIC -> {
                val type = obj["type"]?.jsonPrimitive?.content
                if (type == "content_block_delta") {
                    obj["delta"]?.jsonObject?.get("text")?.jsonPrimitive?.content?.let {
                        emit(LlmEvent.Token(it))
                    }
                }
            }

            AiProviderType.OPENAI, AiProviderType.OPENROUTER, AiProviderType.CUSTOM -> {
                val delta = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject ?: return
                delta["content"]?.jsonPrimitive?.content?.let { emit(LlmEvent.Token(it)) }
                delta["tool_calls"]?.jsonArray?.forEach { tcEl ->
                    val tc = tcEl.jsonObject
                    val index = tc["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val fn = tc["function"]?.jsonObject ?: return@forEach
                    val pair = toolAccumulators.getOrPut(index) { StringBuilder() to StringBuilder() }
                    fn["name"]?.jsonPrimitive?.content?.let { pair.first.append(it) }
                    fn["arguments"]?.jsonPrimitive?.content?.let { pair.second.append(it) }
                }
            }
        }
    }

    private fun estimateCostUsd(modelId: String, totalTokens: Int): Double {
        val perMillion = when {
            modelId.contains("flash", true) -> 0.15
            modelId.contains("mini", true) -> 0.20
            modelId.contains("claude", true) -> 3.00
            modelId.contains("gpt-4o", true) -> 2.50
            else -> 0.50
        }
        return (totalTokens / 1_000_000.0) * perMillion
    }
}
