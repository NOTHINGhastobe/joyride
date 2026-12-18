package inc.`fun`.joyride.provider

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class OpenAiCompatibleProvider(
    private val config: ProviderConfig,
    private val apiKey: String,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 45_000
) : AiProvider {

    override val capabilities: ProviderCapabilities
        get() = config.capabilities

    override suspend fun chatCompletion(request: ChatRequest): ChatResponse = withContext(Dispatchers.IO) {
        if (!config.enabled) throw ProviderException.UnsupportedFeature("Provider ${config.name} is disabled")
        if (config.baseUrl.isBlank()) throw ProviderException.UnsupportedFeature("Base URL is required")
        if (config.modelId.isBlank()) throw ProviderException.UnsupportedFeature("Model ID is required")
        if (apiKey.isBlank()) throw ProviderException.Unauthorized("API key is required")

        val endpoint = buildChatCompletionsUrl(config.baseUrl)
        val payload = buildRequestBody(request).toString().toByteArray(StandardCharsets.UTF_8)
        executeRequest(endpoint, payload, streaming = capabilities.supportsStreaming)
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val response = chatCompletion(
                ChatRequest(
                    messages = listOf(ChatMessage.User("Reply with OK.")),
                    maxTokens = 8,
                    temperature = 0.0
                )
            )
            response.text?.takeIf { it.isNotBlank() } ?: "Connected (${config.modelId})"
        }
    }

    suspend fun listModels(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            if (config.baseUrl.isBlank()) throw ProviderException.UnsupportedFeature("Base URL is required")
            if (apiKey.isBlank()) throw ProviderException.Unauthorized("API key is required")
            val endpoint = buildModelsUrl(config.baseUrl)
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
                config.customHeaders.forEach { (k, v) ->
                    if (!k.equals("Authorization", ignoreCase = true) && k.isNotBlank()) {
                        setRequestProperty(k, v)
                    }
                }
            }
            try {
                val status = conn.responseCode
                if (status !in 200..299) {
                    val errorText = runCatching {
                        conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                    }.getOrNull().orEmpty()
                    throw mapHttpError(status, errorText)
                }
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
                val models = mutableListOf<String>()
                for (i in 0 until data.length()) {
                    val id = data.optJSONObject(i)?.optString("id", "")?.takeIf { it.isNotBlank() } ?: continue
                    models.add(id)
                }
                models.sorted()
            } finally {
                conn.disconnect()
            }
        }
    }

    internal fun buildModelsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.endsWith("/models")) return trimmed
        if (trimmed.endsWith("/chat/completions")) return trimmed.removeSuffix("/chat/completions") + "/models"
        val uri = URL(trimmed)
        val path = uri.path.trimEnd('/')
        return if (path.isEmpty()) "$trimmed/v1/models" else "$trimmed/models"
    }

    internal fun buildChatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.endsWith("/chat/completions")) return trimmed
        val uri = URL(trimmed)
        val path = uri.path.trimEnd('/')
        return if (path.isEmpty()) "$trimmed/v1/chat/completions" else "$trimmed/chat/completions"
    }

    internal fun buildRequestBody(request: ChatRequest): JSONObject {
        val messagesJson = JSONArray()
        for (msg in request.messages) {
            when (msg) {
                is ChatMessage.System -> messagesJson.put(
                    JSONObject().put("role", "system").put("content", msg.text)
                )
                is ChatMessage.User -> {
                    if (msg.jpegBase64 != null && capabilities.supportsVision) {
                        val content = JSONArray()
                            .put(JSONObject().put("type", "text").put("text", msg.text))
                            .put(
                                JSONObject().put("type", "image_url").put(
                                    "image_url",
                                    JSONObject().put("url", "data:image/jpeg;base64,${msg.jpegBase64}")
                                )
                            )
                        messagesJson.put(JSONObject().put("role", "user").put("content", content))
                    } else {
                        messagesJson.put(JSONObject().put("role", "user").put("content", msg.text))
                    }
                }
                is ChatMessage.Assistant -> {
                    val obj = JSONObject().put("role", "assistant")
                    if (msg.text != null) obj.put("content", msg.text) else obj.put("content", JSONObject.NULL)
                    if (msg.toolCalls.isNotEmpty() && capabilities.supportsTools) {
                        val calls = JSONArray()
                        for (tc in msg.toolCalls) {
                            calls.put(
                                JSONObject()
                                    .put("id", tc.id)
                                    .put("type", "function")
                                    .put(
                                        "function",
                                        JSONObject()
                                            .put("name", tc.name)
                                            .put("arguments", tc.argumentsJson)
                                    )
                            )
                        }
                        obj.put("tool_calls", calls)
                    }
                    messagesJson.put(obj)
                }
                is ChatMessage.ToolResult -> {
                    messagesJson.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", msg.toolCallId)
                            .put("content", msg.content)
                    )
                }
            }
        }

        val body = JSONObject()
            .put("model", config.modelId)
            .put("messages", messagesJson)
            .put("max_tokens", request.maxTokens)
            .put("temperature", request.temperature)

        if (capabilities.supportsStreaming) {
            body.put("stream", true)
        }

        if (request.tools.isNotEmpty() && capabilities.supportsTools) {
            val toolsJson = JSONArray()
            for (tool in request.tools) {
                toolsJson.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", tool.name)
                                .put("description", tool.description)
                                .put("parameters", tool.parametersSchema)
                        )
                )
            }
            body.put("tools", toolsJson)
            body.put("tool_choice", "auto")
        }

        return body
    }

    private fun executeRequest(endpoint: String, payload: ByteArray, streaming: Boolean): ChatResponse {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            useCaches = false
            setFixedLengthStreamingMode(payload.size)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", if (streaming) "text/event-stream" else "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
            config.customHeaders.forEach { (k, v) ->
                if (!k.equals("Authorization", ignoreCase = true) && k.isNotBlank()) {
                    setRequestProperty(k, v)
                }
            }
        }

        return try {
            conn.outputStream.use { it.write(payload) }
            val status = conn.responseCode
            if (status !in 200..299) {
                val errorText = runCatching {
                    conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                }.getOrNull().orEmpty()
                throw mapHttpError(status, errorText)
            }

            if (streaming) {
                BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    parseSseStream(reader)
                }
            } else {
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                parseResponseJson(body)
            }
        } catch (e: ProviderException) {
            throw e
        } catch (e: IOException) {
            throw ProviderException.NetworkError("Network error communicating with ${config.name}", e)
        } finally {
            conn.disconnect()
        }
    }

    internal fun mapHttpError(status: Int, errorBody: String): ProviderException {
        val detail = extractErrorMessage(errorBody)
        return when (status) {
            401, 403 -> ProviderException.Unauthorized("Authentication failed (HTTP $status): $detail")
            429 -> ProviderException.RateLimited("Rate limit exceeded (HTTP 429): $detail")
            400, 404, 422 -> ProviderException.UnsupportedFeature("Request rejected (HTTP $status): $detail")
            else -> ProviderException.ServerError(status, "Provider error (HTTP $status): $detail")
        }
    }

    private fun extractErrorMessage(errorBody: String): String {
        if (errorBody.isBlank()) return "No details"
        return runCatching {
            val json = JSONObject(errorBody)
            json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("message").takeIf { it.isNotBlank() }
                ?: errorBody.take(200)
        }.getOrDefault(errorBody.take(200))
    }

    internal fun parseResponseJson(raw: String): ChatResponse {
        val json = JSONObject(raw)
        val choices = json.optJSONArray("choices")
            ?: throw ProviderException.ServerError(200, "Missing choices in response")
        if (choices.length() == 0) {
            throw ProviderException.ServerError(200, "Empty choices in response")
        }
        val choice = choices.getJSONObject(0)
        val finishReason = choice.optString("finish_reason", "").takeIf { it.isNotBlank() }
        val message = choice.optJSONObject("message")
            ?: throw ProviderException.ServerError(200, "Missing message in response")

        val text = if (message.isNull("content")) null else message.optString("content", null)
        val toolCalls = parseToolCalls(message.optJSONArray("tool_calls"))
        return ChatResponse(text = text, toolCalls = toolCalls, finishReason = finishReason)
    }

    internal fun parseSseStream(reader: BufferedReader): ChatResponse {
        val textBuilder = StringBuilder()
        val toolBuilders = mutableMapOf<Int, MutableToolCall>()
        var finishReason: String? = null

        while (true) {
            val line = reader.readLine() ?: break
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]") break
            if (data.isEmpty()) continue

            val chunk = runCatching { JSONObject(data) }.getOrNull() ?: continue
            val choices = chunk.optJSONArray("choices") ?: continue
            if (choices.length() == 0) continue
            val choice = choices.getJSONObject(0)
            val reason = choice.optString("finish_reason", "").takeIf { it.isNotBlank() }
            if (reason != null) finishReason = reason

            val delta = choice.optJSONObject("delta") ?: continue
            if (!delta.isNull("content")) {
                val contentPart = delta.optString("content", "")
                if (contentPart.isNotEmpty()) textBuilder.append(contentPart)
            }
            val tcArray = delta.optJSONArray("tool_calls") ?: continue
            for (i in 0 until tcArray.length()) {
                val tc = tcArray.optJSONObject(i) ?: continue
                val idx = tc.optInt("index", i)
                val builder = toolBuilders.getOrPut(idx) { MutableToolCall() }
                tc.optString("id", "").takeIf { it.isNotBlank() }?.let { builder.id = it }
                val fn = tc.optJSONObject("function")
                if (fn != null) {
                    fn.optString("name", "").takeIf { it.isNotBlank() }?.let { builder.name = it }
                    fn.optString("arguments", "").let { builder.arguments.append(it) }
                }
            }
        }

        val toolCalls = toolBuilders.entries.sortedBy { it.key }.mapNotNull { (_, b) ->
            if (b.name.isBlank()) null
            else ChatToolCall(
                id = b.id.ifBlank { "call_${b.name}" },
                name = b.name,
                argumentsJson = b.arguments.toString().ifBlank { "{}" }
            )
        }
        val finalText = textBuilder.toString().takeIf { it.isNotEmpty() }
        return ChatResponse(text = finalText, toolCalls = toolCalls, finishReason = finishReason)
    }

    private fun parseToolCalls(array: JSONArray?): List<ChatToolCall> {
        if (array == null) return emptyList()
        val result = mutableListOf<ChatToolCall>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "call_$i")
            val fn = obj.optJSONObject("function") ?: continue
            val name = fn.optString("name", "").takeIf { it.isNotBlank() } ?: continue
            val args = fn.optString("arguments", "{}")
            result.add(ChatToolCall(id = id, name = name, argumentsJson = args))
        }
        return result
    }

    private class MutableToolCall {
        var id: String = ""
        var name: String = ""
        val arguments = StringBuilder()
    }
}
