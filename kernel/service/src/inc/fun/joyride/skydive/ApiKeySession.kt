package inc.`fun`.joyride.skydive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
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
 * routing tool calls through Joyride's existing action execution infrastructure.
 */
internal class ApiKeySession(
    private val owner: SkydiveForeground,
    private val task: String,
    private val permission: Intent,
    private val size: Pair<Int, Int>
) : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    fun start() {
        val store = ProviderStore(owner)
        val config = store.selectedProvider()
        val apiKey = config?.let { store.getApiKey(it.id) }
        if (config == null || apiKey.isNullOrBlank()) {
            owner.end("No API key provider configured")
            return
        }
        val provider = OpenAiCompatibleProvider(config, apiKey)
        Log.i(
            "Joyride",
            "ApiKeySession start provider=${config.name} model=${config.modelId} " +
                "vision=${config.capabilities.supportsVision} tools=${config.capabilities.supportsTools} " +
                "stream=${config.capabilities.supportsStreaming}"
        )
        val manager = owner.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(Activity.RESULT_OK, permission)
        setupCapture()
        owner.connected(voice = false)

        scope.launch {
            try {
                runLoop(provider)
            } catch (e: ProviderException.Unauthorized) {
                Log.w("Joyride", "ApiKeySession unauthorized: ${e.message}")
                finishOnMain(e.message ?: "API key unauthorized", denied = true)
            } catch (e: ProviderException) {
                Log.w("Joyride", "ApiKeySession provider error: ${e.javaClass.simpleName}: ${e.message}")
                finishOnMain(e.message ?: "Provider error")
            } catch (e: Exception) {
                Log.w("Joyride", "ApiKeySession interrupted: ${e.javaClass.simpleName}")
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
            Log.i(
                "Joyride",
                "ApiKeySession turn=$turn frame=${frameBase64 != null} " +
                    "finish=${response.finishReason} tools=${response.toolCalls.size} " +
                    "hasText=${!response.text.isNullOrBlank()}"
            )
            history.add(ChatMessage.Assistant(response.text, response.toolCalls))

            if (response.toolCalls.isEmpty()) {
                val summary = response.text?.trim()?.take(180)?.takeIf { it.isNotEmpty() }
                finishOnMain(summary)
                return
            }

            for (call in response.toolCalls) {
                if (closed) return
                if (call.name == "hangup") {
                    Log.i("Joyride", "ApiKeySession tool=hangup")
                    finishOnMain(null)
                    return
                }
                val ok = executeToolCall(call)
                Log.i("Joyride", "ApiKeySession tool=${call.name} ok=$ok")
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
                if (call.name == "wait") {
                    main.postDelayed({ done(true) }, args.optLong("ms", 1000L).coerceIn(100L, 5000L))
                } else {
                    owner.dispatch(call.name, args, done)
                }
            }
        }
    }

    private fun setupCapture() {
        val (w, h) = size
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection?.createVirtualDisplay(
            "JoyrideApiKeyCapture",
            w,
            h,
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
        val (w, h) = size
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * w
            val bitmap = Bitmap.createBitmap(
                w + rowPadding / pixelStride,
                h,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, w, h)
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
        main.post { owner.end(error, accessDenied = denied) }
    }

    override fun close() {
        closed = true
        scope.cancel()
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        projection?.stop()
        projection = null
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
