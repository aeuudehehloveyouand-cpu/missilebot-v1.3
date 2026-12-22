package com.example.missilebot

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object AiClient {
    sealed class Action {
        data class Swipe(val dx: Float, val dy: Float, val duration: Long) : Action()
        data class Hold(val duration: Long) : Action()
        object Release : Action()
        object None : Action()
    }

    private const val MAX_DIMENSION = 768
    private const val JPEG_QUALITY = 60
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val SYSTEM_PROMPT =
        "Ты управляешь ракетой в игре. Отвечай ТОЛЬКО JSON: {\"action\":\"swipe\",\"dx\":число,\"dy\":число,\"duration\":мс} или {\"action\":\"hold\",\"duration\":мс} или {\"action\":\"release\"}. dx отрицательный — влево, положительный — вправо. Не поднимайся слишком высоко (ПВО). Экономь топливо."

    private val inFlight = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "missilebot-ai").apply { isDaemon = true }
    }

    @Volatile var lastError: String = ""

    /**
     * Compresses [bitmap] synchronously on the calling background thread (avoiding
     * recycled-bitmap races when the caller recycles [bitmap] after returning) and
     * dispatches the OpenAI-compatible HTTP request on a daemon single-thread executor.
     *
     * Does NOT recycle the caller's [bitmap].
     */
    fun sendFrame(bitmap: Bitmap, settings: BotSettings, callback: (Action) -> Unit) {
        val urlStr = settings.aiUrl.trim()
        val apiKey = settings.aiKey.replace("\r", "").replace("\n", "").trim()
        val model = settings.aiModel.trim().ifEmpty { BotSettings.DEFAULT_AI_MODEL }
        if (urlStr.isEmpty() || apiKey.isEmpty()) {
            lastError = "ai cfg"
            safeCallback(callback, Action.None)
            return
        }
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            safeCallback(callback, Action.None)
            return
        }
        if (!inFlight.compareAndSet(false, true)) {
            return
        }

        val base64 = try {
            encodeBitmapToBase64Jpeg(bitmap)
        } catch (_: OutOfMemoryError) {
            lastError = "oom"
            inFlight.set(false)
            safeCallback(callback, Action.None)
            return
        } catch (e: Exception) {
            lastError = "enc"
            inFlight.set(false)
            safeCallback(callback, Action.None)
            return
        }

        if (base64.isEmpty()) {
            inFlight.set(false)
            safeCallback(callback, Action.None)
            return
        }

        executor.execute {
            var action: Action = Action.None
            try {
                val payload = buildRequestPayload(model, base64)
                val response = postJson(urlStr, apiKey, payload)
                action = if (response != null) {
                    parseActionFromResponse(response)
                } else {
                    Action.None
                }
            } catch (e: Exception) {
                lastError = e.javaClass.simpleName
                action = Action.None
            } finally {
                inFlight.set(false)
                safeCallback(callback, action)
            }
        }
    }

    private fun encodeBitmapToBase64Jpeg(bitmap: Bitmap): String {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        val scaled: Bitmap = if (longest > MAX_DIMENSION) {
            val ratio = MAX_DIMENSION.toFloat() / longest.toFloat()
            val nw = (w * ratio).toInt().coerceAtLeast(1)
            val nh = (h * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        try {
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                return ""
            }
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    internal fun buildRequestPayload(model: String, base64Jpeg: String): String {
        val systemMsg = JSONObject().apply {
            put("role", "system")
            put("content", SYSTEM_PROMPT)
        }
        val textPart = JSONObject().apply {
            put("type", "text")
            put("text", "Текущий кадр. Реши действие.")
        }
        val imageUrlObj = JSONObject().apply {
            put("url", "data:image/jpeg;base64,$base64Jpeg")
        }
        val imagePart = JSONObject().apply {
            put("type", "image_url")
            put("image_url", imageUrlObj)
        }
        val userContent = JSONArray().apply {
            put(textPart)
            put(imagePart)
        }
        val userMsg = JSONObject().apply {
            put("role", "user")
            put("content", userContent)
        }
        val messages = JSONArray().apply {
            put(systemMsg)
            put(userMsg)
        }
        return JSONObject().apply {
            put("model", model)
            put("messages", messages)
            put("max_tokens", 100)
        }.toString()
    }

    private fun postJson(urlStr: String, apiKey: String, jsonBody: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            val proto = url.protocol.lowercase()
            if (proto != "http" && proto != "https") {
                lastError = "bad url"
                return null
            }
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Content-Type", "application/json")
            }
            val bytes = jsonBody.toByteArray(Charsets.UTF_8)
            conn.outputStream.use { os ->
                os.write(bytes)
                os.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).readText()
            } ?: ""
            if (code in 200..299) {
                lastError = ""
                body
            } else {
                lastError = "http $code"
                null
            }
        } finally {
            conn?.disconnect()
        }
    }

    internal fun parseActionFromResponse(responseBody: String): Action {
        return try {
            val root = JSONObject(responseBody)
            val choices = root.optJSONArray("choices") ?: run {
                lastError = "parse"
                return Action.None
            }
            val first = choices.optJSONObject(0) ?: run {
                lastError = "parse"
                return Action.None
            }
            val message = first.optJSONObject("message") ?: run {
                lastError = "parse"
                return Action.None
            }
            val content = message.optString("content", "")
            parseActionFromContent(content)
        } catch (_: Exception) {
            lastError = "parse"
            Action.None
        }
    }

    internal fun parseActionFromContent(content: String): Action {
        val candidates = extractJsonObjects(content)
        for (jsonStr in candidates) {
            val obj = try {
                JSONObject(jsonStr)
            } catch (_: Exception) {
                continue
            }
            if (!obj.has("action")) continue
            val actionName = obj.optString("action", "").trim().lowercase()
            return when (actionName) {
                "swipe" -> {
                    val dxRaw = obj.optDouble("dx", 0.0)
                    val dyRaw = obj.optDouble("dy", 0.0)
                    val durRaw = obj.optDouble("duration", 180.0)
                    val dx = dxRaw.toFloat().let { if (it.isFinite()) it else 0f }
                    val dy = dyRaw.toFloat().let { if (it.isFinite()) it else 0f }
                    val duration = if (durRaw.isFinite()) durRaw.toLong().coerceIn(50L, 2000L) else 180L
                    lastError = ""
                    Action.Swipe(dx, dy, duration)
                }
                "hold" -> {
                    val durRaw = obj.optDouble("duration", 300.0)
                    val duration = if (durRaw.isFinite()) durRaw.toLong().coerceIn(50L, 5000L) else 300L
                    lastError = ""
                    Action.Hold(duration)
                }
                "release" -> {
                    lastError = ""
                    Action.Release
                }
                "none" -> {
                    lastError = ""
                    Action.None
                }
                else -> {
                    lastError = "parse"
                    Action.None
                }
            }
        }
        lastError = "parse"
        return Action.None
    }

    private fun extractJsonObjects(raw: String): List<String> {
        var text = raw.trim()
        if (text.isEmpty()) return emptyList()
        // Strip markdown code fences if present (including single-line and unclosed fences).
        if (text.startsWith("```")) {
            val firstNewline = text.indexOf('\n')
            text = if (firstNewline >= 0) {
                text.substring(firstNewline + 1)
            } else {
                val afterFence = text.substring(3).trimStart()
                val braceIdx = afterFence.indexOf('{')
                if (braceIdx >= 0) afterFence.substring(braceIdx) else afterFence
            }
            val closingFence = text.lastIndexOf("```")
            if (closingFence > 0) {
                text = text.substring(0, closingFence)
            }
            text = text.trim()
        }
        val results = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val c = text[i]
            if (depth > 0 && inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> if (depth > 0) inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> if (depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        results.add(text.substring(start, i + 1))
                        start = -1
                    }
                }
            }
        }
        return results
    }

    private fun safeCallback(callback: (Action) -> Unit, action: Action) {
        try {
            callback(action)
        } catch (_: Exception) {}
    }
}
