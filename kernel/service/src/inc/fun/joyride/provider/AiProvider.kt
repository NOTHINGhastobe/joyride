package inc.`fun`.joyride.provider

import org.json.JSONObject

data class ChatToolDefinition(
    val name: String,
    val description: String,
    val parametersSchema: JSONObject
)

data class ChatToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String
)

sealed class ChatMessage(val role: String) {
    class System(val text: String) : ChatMessage("system")
    class User(val text: String, val jpegBase64: String? = null) : ChatMessage("user")
    class Assistant(val text: String?, val toolCalls: List<ChatToolCall> = emptyList()) : ChatMessage("assistant")
    class ToolResult(val toolCallId: String, val content: String) : ChatMessage("tool")
}

data class ChatRequest(
    val messages: List<ChatMessage>,
    val tools: List<ChatToolDefinition> = emptyList(),
    val maxTokens: Int = 512,
    val temperature: Double = 0.2
)

data class ChatResponse(
    val text: String?,
    val toolCalls: List<ChatToolCall> = emptyList(),
    val finishReason: String? = null
)

sealed class ProviderException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized(message: String) : ProviderException(message)
    class RateLimited(message: String) : ProviderException(message)
    class UnsupportedFeature(message: String) : ProviderException(message)
    class NetworkError(message: String, cause: Throwable? = null) : ProviderException(message, cause)
    class ServerError(val statusCode: Int, message: String) : ProviderException(message)
}

interface AiProvider {
    val capabilities: ProviderCapabilities
    suspend fun chatCompletion(request: ChatRequest): ChatResponse
    suspend fun testConnection(): Result<String>
}
