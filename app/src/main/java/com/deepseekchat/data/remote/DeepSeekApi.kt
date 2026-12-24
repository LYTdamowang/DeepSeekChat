package com.deepseekchat.data.remote

import android.util.Log
import com.deepseekchat.util.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeepSeekApi @Inject constructor() {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(600, TimeUnit.SECONDS)
        .socketFactory(KeepAliveSocketFactory())
        .build()
    private val currentCall = AtomicReference<okhttp3.Call?>(null)
    private val currentResponse = AtomicReference<okhttp3.Response?>(null)

    fun cancelStreaming() {
        val call = currentCall.getAndSet(null)
        val response = currentResponse.getAndSet(null)
        if (call != null || response != null) {
            Thread {
                call?.cancel()
                response?.close()
            }.start()
        }
    }

    suspend fun fetchModels(
        apiKey: String,
        baseUrl: String = SettingsManager.DEFAULT_BASE_URL
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val baseModelsUrl = normalizeModelsUrl(baseUrl)
            val firstUrl = if (
                baseModelsUrl.contains("anthropic.com", ignoreCase = true) &&
                !baseModelsUrl.contains("?")
            ) {
                "$baseModelsUrl?limit=1000"
            } else {
                baseModelsUrl
            }

            val allModels = LinkedHashSet<String>()
            val seenCursors = mutableSetOf<String>()
            var nextUrl: String? = firstUrl
            var pageCount = 0

            while (nextUrl != null && pageCount < 5) {
                val httpRequest = Request.Builder()
                    .url(nextUrl)
                    .get()
                    .apply {
                        if (apiKey.isNotBlank()) {
                            header("Authorization", "Bearer $apiKey")
                        }
                    }
                    .build()
                val body = client.newCall(httpRequest).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw Exception(parseApiErrorMessage(response.code, text))
                    }
                    text
                }
                val page = parseModelsListJson(body)
                allModels.addAll(page.models)
                pageCount++

                val cursor = page.nextCursor?.trim()
                if (page.hasMore && !cursor.isNullOrBlank() && seenCursors.add(cursor)) {
                    val encodedCursor = URLEncoder.encode(cursor, StandardCharsets.UTF_8.name())
                    val sep = if (firstUrl.contains("?")) "&" else "?"
                    nextUrl = "$firstUrl$sep${page.cursorParam}=$encodedCursor"
                } else {
                    nextUrl = null
                }
            }

            allModels
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
        }
    }

    fun streamChat(
        apiKey: String,
        request: ChatRequest,
        baseUrl: String = SettingsManager.DEFAULT_BASE_URL
    ): Flow<StreamEvent> = flow {
        val requestJson = json.encodeToString(ChatRequest.serializer(), request)
        val endpoint = normalizeChatCompletionsUrl(baseUrl)
        Log.d("DeepSeekAPI", "Endpoint: $endpoint, Model: ${request.model}")

        val httpRequest = Request.Builder()
            .url(endpoint)
            .post(requestJson.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .build()

        val call = client.newCall(httpRequest)
        currentCall.set(call)
        val response = try {
            call.execute()
        } finally {
            currentCall.compareAndSet(call, null)
        }

        currentResponse.set(response)
        try {
            Log.d("DeepSeekAPI", "HTTP ${response.code}, type: ${response.header("content-type")}")

            if (!response.isSuccessful) {
                val err = response.body?.string() ?: ""
                Log.e("DeepSeekAPI", "Error: $err")
                val msg = parseApiErrorMessage(response.code, err)
                throw Exception(msg)
            }

            val body = response.body ?: throw Exception("服务器返回空响应")
            val source = body.source()
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (line.isBlank()) continue
                if (line.startsWith("data: ")) {
                    val data = line.removePrefix("data: ").trim()
                    if (data == "[DONE]") break
                    try {
                        val chunk = json.decodeFromString<ChatStreamChunk>(data)
                        val delta = chunk.choices?.firstOrNull()?.delta ?: continue
                        val reasoningContent = delta.reasoningContent
                        val text = delta.content
                        if (!reasoningContent.isNullOrEmpty()) emit(StreamEvent.Reasoning(reasoningContent))
                        if (!text.isNullOrEmpty()) emit(StreamEvent.Content(text))
                    } catch (_: Exception) { }
                }
            }
        } finally {
            currentResponse.compareAndSet(response, null)
            response.close()
        }
    }.flowOn(Dispatchers.IO)

    private fun parseApiErrorMessage(code: Int, body: String): String {
        // Try to extract error message from API response body
        val apiMsg = try {
            val obj = org.json.JSONObject(body)
            obj.optJSONObject("error")?.optString("message", "")
                ?: ""
        } catch (_: Exception) { "" }

        val detail = if (apiMsg.isNotBlank()) " ($apiMsg)" else ""
        return when (code) {
            401 -> "认证失败，请检查 API Key 是否正确$detail"
            402 -> "账户余额不足，请充值$detail"
            403 -> "访问被拒绝$detail"
            429 -> "请求太频繁，请稍后重试$detail"
            500 -> "服务器内部错误$detail"
            502 -> "服务器网关错误$detail"
            503 -> "服务暂时不可用，请稍后重试$detail"
            else -> "API 请求失败 (HTTP $code)$detail"
        }
    }

    internal data class ParsedModelsPage(
        val models: List<String>,
        val hasMore: Boolean = false,
        val nextCursor: String? = null,
        val cursorParam: String = "after_id"
    )

    companion object {
        private val modelsParserJson = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun parseModelsListJson(body: String): ParsedModelsPage {
            val root = runCatching { modelsParserJson.parseToJsonElement(body) }.getOrNull()
                ?: return ParsedModelsPage(emptyList())

            val array: JsonArray? = when (root) {
                is JsonArray -> root
                is JsonObject -> {
                    (root["data"] as? JsonArray)
                        ?: (root["models"] as? JsonArray)
                        ?: (root["items"] as? JsonArray)
                }
                else -> null
            }

            val models = LinkedHashSet<String>()
            if (array != null) {
                for (elem in array) {
                    val id = when (elem) {
                        is JsonPrimitive -> if (elem.isString) elem.contentOrNull else null
                        is JsonObject -> {
                            (elem["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                                ?: (elem["model"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                                ?: (elem["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                        }
                        else -> null
                    }?.trim()
                    if (!id.isNullOrEmpty()) {
                        models.add(id)
                    }
                }
            }

            var hasMore = false
            var nextCursor: String? = null
            var cursorParam = "after_id"
            if (root is JsonObject) {
                hasMore = (root["has_more"] as? JsonPrimitive)?.booleanOrNull ?: false
                val lastId = (root["last_id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val nextPageToken = (root["next_page_token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val nextCursorField = (root["next_cursor"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                when {
                    nextPageToken != null -> {
                        nextCursor = nextPageToken
                        cursorParam = "page_token"
                        hasMore = true
                    }
                    nextCursorField != null -> {
                        nextCursor = nextCursorField
                        cursorParam = "cursor"
                        hasMore = true
                    }
                    lastId != null -> {
                        nextCursor = lastId
                        cursorParam = "after_id"
                    }
                }
            }

            return ParsedModelsPage(
                models = models.toList(),
                hasMore = hasMore,
                nextCursor = nextCursor,
                cursorParam = cursorParam
            )
        }

        fun normalizeChatCompletionsUrl(rawBaseUrl: String): String {
            val cleaned = cleanBaseUrl(rawBaseUrl)
            if (cleaned.endsWith("/chat/completions")) return cleaned
            val uri = runCatching { URI(cleaned) }.getOrNull()
            val path = uri?.path.orEmpty().trimEnd('/')
            return if (path.isEmpty()) {
                "$cleaned/v1/chat/completions"
            } else {
                "$cleaned/chat/completions"
            }
        }

        fun normalizeModelsUrl(rawBaseUrl: String): String {
            val cleaned = cleanBaseUrl(rawBaseUrl)
            if (cleaned.endsWith("/chat/completions")) {
                return cleaned.removeSuffix("/chat/completions") + "/models"
            }
            if (cleaned.endsWith("/models")) return cleaned
            val uri = runCatching { URI(cleaned) }.getOrNull()
            val path = uri?.path.orEmpty().trimEnd('/')
            return if (path.isEmpty()) {
                "$cleaned/v1/models"
            } else {
                "$cleaned/models"
            }
        }

        fun isOfficialDeepSeekUrl(rawBaseUrl: String): Boolean {
            val host = runCatching { URI(cleanBaseUrl(rawBaseUrl)).host }.getOrNull().orEmpty()
            return host.equals("api.deepseek.com", ignoreCase = true) ||
                host.endsWith(".deepseek.com", ignoreCase = true)
        }

        private fun cleanBaseUrl(rawBaseUrl: String): String {
            val trimmed = rawBaseUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return SettingsManager.DEFAULT_BASE_URL
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }
    }
}

private class KeepAliveSocketFactory : javax.net.SocketFactory() {
    private val default = javax.net.SocketFactory.getDefault()

    private fun enableKeepAlive(socket: java.net.Socket): java.net.Socket {
        socket.keepAlive = true
        return socket
    }

    override fun createSocket() = enableKeepAlive(default.createSocket())
    override fun createSocket(host: String, port: Int) =
        enableKeepAlive(default.createSocket(host, port))
    override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int) =
        enableKeepAlive(default.createSocket(host, port, localHost, localPort))
    override fun createSocket(addr: java.net.InetAddress, port: Int) =
        enableKeepAlive(default.createSocket(addr, port))
    override fun createSocket(addr: java.net.InetAddress, port: Int, localAddr: java.net.InetAddress, localPort: Int) =
        enableKeepAlive(default.createSocket(addr, port, localAddr, localPort))
}
