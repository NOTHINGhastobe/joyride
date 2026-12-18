package inc.`fun`.joyride.provider

import org.json.JSONArray
import org.json.JSONObject

enum class AuthMode(val wire: String) {
    CHATGPT_OAUTH("chatgpt_oauth"),
    API_KEY("api_key");

    companion object {
        fun fromWire(value: String?): AuthMode =
            entries.firstOrNull { it.wire == value } ?: CHATGPT_OAUTH
    }
}

data class ProviderCapabilities(
    val supportsVision: Boolean = true,
    val supportsTools: Boolean = true,
    val supportsStreaming: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("supportsVision", supportsVision)
        .put("supportsTools", supportsTools)
        .put("supportsStreaming", supportsStreaming)

    companion object {
        fun fromJson(json: JSONObject?): ProviderCapabilities {
            if (json == null) return ProviderCapabilities()
            return ProviderCapabilities(
                supportsVision = json.optBoolean("supportsVision", true),
                supportsTools = json.optBoolean("supportsTools", true),
                supportsStreaming = json.optBoolean("supportsStreaming", false)
            )
        }
    }
}

/**
 * Non-secret provider configuration. API keys are never stored in this model
 * so that configs can be safely serialized, exported, or logged.
 */
data class ProviderConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val modelId: String,
    val customHeaders: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val capabilities: ProviderCapabilities = ProviderCapabilities()
) {
    fun toJson(): JSONObject {
        val headersJson = JSONObject()
        customHeaders.forEach { (k, v) -> headersJson.put(k, v) }
        return JSONObject()
            .put("id", id)
            .put("name", name)
            .put("baseUrl", baseUrl)
            .put("modelId", modelId)
            .put("customHeaders", headersJson)
            .put("enabled", enabled)
            .put("capabilities", capabilities.toJson())
    }

    companion object {
        fun fromJson(json: JSONObject): ProviderConfig {
            val headers = mutableMapOf<String, String>()
            val headersJson = json.optJSONObject("customHeaders")
            if (headersJson != null) {
                val keys = headersJson.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    headers[k] = headersJson.optString(k, "")
                }
            }
            return ProviderConfig(
                id = json.getString("id"),
                name = json.getString("name"),
                baseUrl = json.getString("baseUrl"),
                modelId = json.optString("modelId", ""),
                customHeaders = headers,
                enabled = json.optBoolean("enabled", true),
                capabilities = ProviderCapabilities.fromJson(json.optJSONObject("capabilities"))
            )
        }

        fun listToJson(list: List<ProviderConfig>): JSONArray =
            JSONArray().apply { list.forEach { put(it.toJson()) } }

        fun listFromJson(array: JSONArray?): List<ProviderConfig> {
            if (array == null) return emptyList()
            val result = mutableListOf<ProviderConfig>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                result.add(fromJson(obj))
            }
            return result
        }
    }
}

object ProviderPresets {
    val all: List<ProviderConfig> = listOf(
        ProviderConfig(
            id = "openai",
            name = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "gemini",
            name = "Google Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            modelId = "gemini-2.5-flash",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "anthropic",
            name = "Anthropic (Compatible Gateway)",
            baseUrl = "https://api.anthropic.com/v1",
            modelId = "claude-sonnet-4-20250514",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = false)
        ),
        ProviderConfig(
            id = "nvidia",
            name = "NVIDIA NIM / Build",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            modelId = "meta/llama-3.2-90b-vision-instruct",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "openrouter",
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            modelId = "openai/gpt-4o-mini",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "groq",
            name = "Groq",
            baseUrl = "https://api.groq.com/openai/v1",
            modelId = "llama-3.3-70b-versatile",
            capabilities = ProviderCapabilities(supportsVision = false, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "deepseek",
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            modelId = "deepseek-chat",
            capabilities = ProviderCapabilities(supportsVision = false, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "mistral",
            name = "Mistral",
            baseUrl = "https://api.mistral.ai/v1",
            modelId = "pixtral-large-latest",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "together",
            name = "Together AI",
            baseUrl = "https://api.together.xyz/v1",
            modelId = "meta-llama/Llama-3.2-11B-Vision-Instruct-Turbo",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "fireworks",
            name = "Fireworks AI",
            baseUrl = "https://api.fireworks.ai/inference/v1",
            modelId = "accounts/fireworks/models/llama-v3p2-11b-vision-instruct",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "cerebras",
            name = "Cerebras",
            baseUrl = "https://api.cerebras.ai/v1",
            modelId = "llama-3.3-70b",
            capabilities = ProviderCapabilities(supportsVision = false, supportsTools = true, supportsStreaming = true)
        ),
        ProviderConfig(
            id = "custom",
            name = "Custom OpenAI-Compatible",
            baseUrl = "",
            modelId = "",
            capabilities = ProviderCapabilities(supportsVision = true, supportsTools = true, supportsStreaming = false)
        )
    )
}
