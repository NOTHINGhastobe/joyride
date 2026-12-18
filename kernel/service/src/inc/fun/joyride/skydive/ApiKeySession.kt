package inc.`fun`.joyride.skydive

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Size
import inc.`fun`.joyride.provider.ChatMessage
import inc.`fun`.joyride.provider.ChatRequest
import inc.`fun`.joyride.provider.ChatToolCall
import inc.`fun`.joyride.provider.ChatToolDefinition
import inc.`fun`.joyride.provider.OpenAiCompatibleProvider
import inc.`fun`.joyride.provider.ProviderException
import inc.`fun`.joyride.provider.ProviderStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Runs an OpenAI-compatible Chat Completions session using the configured API key provider,
 * routing tool calls through Joyride's existing pointer/accessibility action infrastructure.
 */
internal class ApiKeySession(
    private val owner: SkydiveForeground,
    private val task: String,
    private val projection: MediaProjection,
    private val size: Size
) : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val main = Handler(Looper.getMainLooper())
    private val pointer = SkydivePointer(owner)
    @Volatile private var closed = false
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    fun start() {
        val store = ProviderStore(owner)
        val config = store.selectedProvider()
        val apiKey = config?.let { store.getApiKey(it.id) }
        if (config == null || apiKey.isNullOrBlank()) {
            owner.finish("No API key provider configured")
            return
        }
        val provider = OpenAiCompatibleProvider(config, apiKey)
        setupCapture()
        owner.activate()

        scope.launch {
            try {
                runLoop(provider)
            } catch (e: ProviderException.Unauthorized) {
                finishOnMain(e.message ?: "API key unauthorized", denied = true)
            } catch (e: ProviderException) {
                finishOnMain(e.message ?: "Provider error")
            } catch (e: Exception) {
                if (!closed) finishOnMain("Session interrupted")
            }
        }
    }

    private suspend fun runLoop(provider: OpenAiCompatibleProvider) {
        val history = mutableListOf<ChatMessage>(
            ChatMessage.System(
                "You are Joyride, an Android assistant. Complete the user's request by inspecting the screen " +
                    "and calling the available UI action tools. Call hangup when finished."
            )
        )
        val tools = if (provider.capabilities.supportsTools) defaultTools() else emptyList()
        var turn = 0
        val maxTurns = 30

        while (!closed && turn < maxTurns) {
            turn++
            val frameBase64 = if (provider.capabilities.supportsVision) captureJpegBase64() else null
            val prompt = if (turn == 1) {
                if (task.isNotBlank()) "Task: $task" else "Inspect the screen and assist the user."
            } else {
                "Updated screen after previous action."
            }
            history.add(ChatMessage.User(prompt, jpegBase64 = frameBase64))

            val response = provider.chatCompletion(
                ChatRequest(messages = history, tools = tools, maxTokens = 512, temperature = 0.2)
            )
            history.add(ChatMessage.Assistant(response.text, response.toolCalls))

            if (response.toolCalls.isEmpty()) {
                finishOnMain(null)
                return
            }

            for (call in response.toolCalls) {
                if (closed) return
                if (call.name == "hangup") {
                    finishOnMain(null)
                    return
                }
                val ok = executeToolCall(call)
                history.add(ChatMessage.ToolResult(call.id, if (ok) "ok" else "failed"))
                delay(350)
            }
        }
        if (!closed) finishOnMain(null)
    }

    private suspend fun executeToolCall(call: ChatToolCall): Boolean {
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrNull() ?: JSONObject()
        return suspendCancellableCoroutine { cont ->
            main.post {
                if (closed) {
                    if (cont.isActive) cont.resume(false)
                    return@post
                }
                val done: (Boolean) -> Unit = { ok ->
                    if (cont.isActive) cont.resume(ok)
                }
                when (call.name) {
                    "click" -> pointer.click(
                        args.optDouble("x", 0.5).toFloat(),
                        args.optDouble("y", 0.5).toFloat(),
                        done
                    )
                    "long_press" -> pointer.longPress(
                        args.optDouble("x", 0.5).toFloat(),
                        args.optDouble("y", 0.5).toFloat(),
                        done
                    )
                    "scroll" -> pointer.scroll(
                        args.optDouble("x", 0.5).toFloat(),
                        args.optDouble("y", 0.5).toFloat(),
                        args.optString("direction", "down"),
                        done
                    )
                    "back" -> pointer.back(done)
                    "home" -> pointer.home(done)
                    "wait" -> main.postDelayed({ done(true) }, args.optLong("ms", 1000L).coerceIn(100L, 5000L))
                    else -> done(false)
                }
            }
        }
    }

    private fun setupCapture() {
        val reader = ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "JoyrideApiKeyCapture",
            size.width,
            size.height,
            owner.resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            null
        )
    }

    private fun captureJpegBase64(): String? {
        val reader = imageReader ?: return null
        val image = reader.acquireLatestImage() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * size.width
            val bitmap = Bitmap.createBitmap(
                size.width + rowPadding / pixelStride,
                size.height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, size.width, size.height)
            if (cropped !== bitmap) bitmap.recycle()
            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 70, out)
            cropped.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        } finally {
            image.close()
        }
    }

    private fun finishOnMain(error: String?, denied: Boolean = false) {
        if (closed) return
        main.post { owner.finish(error, denied) }
    }

    override fun close() {
        closed = true
        scope.cancel()
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        pointer.close()
    }

    private fun defaultTools(): List<ChatToolDefinition> {
        fun xySchema() = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("x", JSONObject().put("type", "number").put("description", "Normalized X (0..1)"))
                    .put("y", JSONObject().put("type", "number").put("description", "Normalized Y (0..1)"))
            )
            .put("required", JSONArray().put("x").put("y"))

        return listOf(
            ChatToolDefinition("click", "Tap at normalized screen coordinates (x, y).", xySchema()),
            ChatToolDefinition("long_press", "Long-press at normalized screen coordinates (x, y).", xySchema()),
            ChatToolDefinition(
                "scroll",
                "Scroll at (x, y) in direction up, down, left, or right.",
                JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("x", JSONObject().put("type", "number"))
                            .put("y", JSONObject().put("type", "number"))
                            .put("direction", JSONObject().put("type", "string"))
                    )
                    .put("required", JSONArray().put("direction"))
            ),
            ChatToolDefinition("back", "Press Android Back.", JSONObject().put("type", "object")),
            ChatToolDefinition("home", "Press Android Home.", JSONObject().put("type", "object")),
            ChatToolDefinition(
                "wait",
                "Wait for ms milliseconds.",
                JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject().put("ms", JSONObject().put("type", "integer")))
            ),
            ChatToolDefinition("hangup", "End the session when the task is complete.", JSONObject().put("type", "object"))
        )
    }
}
