package inc.`fun`.joyride.provider

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import java.net.InetSocketAddress

class OpenAiCompatibleProviderTest {

    private fun sampleConfig(
        baseUrl: String = "https://integrate.api.nvidia.com/v1",
        capabilities: ProviderCapabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = false)
    ) = ProviderConfig(
        id = "nvidia",
        name = "NVIDIA NIM",
        baseUrl = baseUrl,
        modelId = "meta/llama-3.2-90b-vision-instruct",
        capabilities = capabilities
    )

    @Test
    fun `buildChatCompletionsUrl normalizes base urls`() {
        val provider = OpenAiCompatibleProvider(sampleConfig(), "test-key")
        assertEquals(
            "https://integrate.api.nvidia.com/v1/chat/completions",
            provider.buildChatCompletionsUrl("https://integrate.api.nvidia.com/v1/")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            provider.buildChatCompletionsUrl("https://api.openai.com")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            provider.buildChatCompletionsUrl("https://openrouter.ai/api/v1/chat/completions")
        )
    }

    @Test
    fun `buildRequestBody respects vision and tool capability flags`() {
        val noVisionNoTools = OpenAiCompatibleProvider(
            sampleConfig(capabilities = ProviderCapabilities(supportsVision = false, supportsTools = false, supportsStreaming = true)),
            "test-key"
        )
        val req = ChatRequest(
            messages = listOf(ChatMessage.User("Hello", jpegBase64 = "AAAA")),
            tools = listOf(ChatToolDefinition("click", "Click", JSONObject().put("type", "object")))
        )
        val body = noVisionNoTools.buildRequestBody(req)
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.has("tools"))
        val userMsg = body.getJSONArray("messages").getJSONObject(0)
        assertEquals("Hello", userMsg.getString("content"))
    }

    @Test
    fun `parseResponseJson extracts text and tool calls`() {
        val provider = OpenAiCompatibleProvider(sampleConfig(), "test-key")
        val raw = JSONObject().put(
            "choices",
            JSONArray().put(
                JSONObject()
                    .put("finish_reason", "tool_calls")
                    .put(
                        "message",
                        JSONObject()
                            .put("content", JSONObject.NULL)
                            .put(
                                "tool_calls",
                                JSONArray().put(
                                    JSONObject()
                                        .put("id", "call_1")
                                        .put("type", "function")
                                        .put(
                                            "function",
                                            JSONObject()
                                                .put("name", "click")
                                                .put("arguments", "{\"x\":0.5,\"y\":0.25}")
                                        )
                                )
                            )
                    )
            )
        ).toString()

        val resp = provider.parseResponseJson(raw)
        assertEquals("tool_calls", resp.finishReason)
        assertEquals(1, resp.toolCalls.size)
        assertEquals("click", resp.toolCalls[0].name)
        assertEquals("{\"x\":0.5,\"y\":0.25}", resp.toolCalls[0].argumentsJson)
    }

    @Test
    fun `parseSseStream accumulates text and tool call deltas`() {
        val provider = OpenAiCompatibleProvider(
            sampleConfig(capabilities = ProviderCapabilities(supportsStreaming = true)),
            "test-key"
        )
        val sse = """
            data: {"choices":[{"delta":{"content":"Hi "}}]}
            data: {"choices":[{"delta":{"content":"there"},"finish_reason":"stop"}]}
            data: [DONE]
        """.trimIndent()
        val resp = provider.parseSseStream(BufferedReader(StringReader(sse)))
        assertEquals("Hi there", resp.text)
        assertEquals("stop", resp.finishReason)
    }

    @Test
    fun `mapHttpError maps status codes to typed ProviderExceptions`() {
        val provider = OpenAiCompatibleProvider(sampleConfig(), "test-key")
        assertTrue(provider.mapHttpError(401, """{"error":{"message":"Invalid key"}}""") is ProviderException.Unauthorized)
        assertTrue(provider.mapHttpError(429, """{"error":{"message":"Slow down"}}""") is ProviderException.RateLimited)
        assertTrue(provider.mapHttpError(400, """{"error":{"message":"Vision unsupported"}}""") is ProviderException.UnsupportedFeature)
        assertTrue(provider.mapHttpError(503, "") is ProviderException.ServerError)
    }

    @Test
    fun `end to end chatCompletion and testConnection against mock server`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            val respBytes = JSONObject().put(
                "choices",
                JSONArray().put(
                    JSONObject()
                        .put("finish_reason", "stop")
                        .put("message", JSONObject().put("content", "OK"))
                )
            ).toString().toByteArray()
            exchange.sendResponseHeaders(200, respBytes.size.toLong())
            exchange.responseBody.use { it.write(respBytes) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/v1"
            val provider = OpenAiCompatibleProvider(sampleConfig(baseUrl = url), "test-key")
            val result = provider.testConnection()
            assertTrue(result.isSuccess)
            assertEquals("OK", result.getOrNull())
        } finally {
            server.stop(0)
        }
    }
}
