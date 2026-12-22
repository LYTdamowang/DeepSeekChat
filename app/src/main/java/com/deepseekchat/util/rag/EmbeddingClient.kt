package com.deepseekchat.util.rag

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

@Serializable
private data class EmbeddingRequestDto(
    val model: String,
    val input: List<String>
)

@Serializable
private data class EmbeddingResponseDto(
    val data: List<EmbeddingItemDto> = emptyList()
)

@Serializable
private data class EmbeddingItemDto(
    val index: Int = 0,
    val embedding: List<Float> = emptyList()
)

@Serializable
private data class EmbeddingErrorWrapper(
    val error: EmbeddingErrorDetail? = null,
    val message: String? = null
)

@Serializable
private data class EmbeddingErrorDetail(
    val message: String? = null,
    @SerialName("code") val code: String? = null
)

@Singleton
class EmbeddingClient @Inject constructor() {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun embedBatch(
        apiKey: String,
        texts: List<String>,
        model: String = DEFAULT_MODEL,
        batchSize: Int = 16
    ): Result<List<FloatArray>> = withContext(Dispatchers.IO) {
        runCatching {
            if (texts.isEmpty()) return@runCatching emptyList()
            val allVectors = mutableListOf<FloatArray>()
            for (batch in texts.chunked(batchSize)) {
                val payload = json.encodeToString(EmbeddingRequestDto(model = model, input = batch))
                val request = Request.Builder()
                    .url(ENDPOINT)
                    .post(payload.toRequestBody("application/json".toMediaType()))
                    .header("Authorization", "Bearer $apiKey")
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val detail = runCatching {
                            val parsed = json.decodeFromString<EmbeddingErrorWrapper>(bodyStr)
                            parsed.error?.message ?: parsed.message
                        }.getOrNull().orEmpty()
                        val msg = when (response.code) {
                            401 -> "硅基流动 API Key 无效"
                            429 -> "向量服务请求过于频繁或额度不足"
                            else -> "向量服务失败 (HTTP ${response.code})"
                        }
                        throw IllegalStateException(if (detail.isNotBlank()) "$msg ($detail)" else msg)
                    }
                    val parsed = json.decodeFromString<EmbeddingResponseDto>(bodyStr)
                    val sorted = parsed.data.sortedBy { it.index }
                    if (sorted.size != batch.size) {
                        throw IllegalStateException("向量返回数量异常 (${sorted.size}/${batch.size})")
                    }
                    sorted.forEach { item ->
                        allVectors.add(normalizeL2(item.embedding.toFloatArray()))
                    }
                }
            }
            allVectors
        }
    }

    companion object {
        const val ENDPOINT = "https://api.siliconflow.cn/v1/embeddings"
        const val DEFAULT_MODEL = "BAAI/bge-m3"

        fun normalizeL2(vector: FloatArray): FloatArray {
            var sumSq = 0.0
            for (v in vector) sumSq += v * v
            val norm = sqrt(sumSq).toFloat()
            if (norm <= 1e-12f) return vector
            return FloatArray(vector.size) { idx -> vector[idx] / norm }
        }

        fun dotProduct(a: FloatArray, b: FloatArray): Double {
            val len = minOf(a.size, b.size)
            var sum = 0.0
            for (i in 0 until len) {
                sum += a[i] * b[i]
            }
            return sum
        }

        fun toByteArray(vector: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in vector) buf.putFloat(v)
            return buf.array()
        }

        fun fromByteArray(bytes: ByteArray): FloatArray {
            if (bytes.size % 4 != 0) return FloatArray(0)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(bytes.size / 4) { buf.getFloat() }
        }

        /**
         * Port of ai-service/service/kb_store.py Z-score gate baseline estimation.
         */
        fun passesZScoreGate(
            topScore: Double,
            allVectors: List<FloatArray>,
            minZ: Double = 1.5,
            samplePairs: Int = 120
        ): Boolean {
            if (allVectors.size < 8) return true
            val step = maxOf(1, allVectors.size / 20)
            val sampled = allVectors.filterIndexed { index, _ -> index % step == 0 }
            if (sampled.size < 4) return true

            val scores = mutableListOf<Double>()
            for (i in sampled.indices) {
                for (j in i + 1 until sampled.size) {
                    scores.add(dotProduct(sampled[i], sampled[j]))
                    if (scores.size >= samplePairs) break
                }
                if (scores.size >= samplePairs) break
            }
            if (scores.size < 3) return true
            val mean = scores.average()
            val variance = scores.sumOf { (it - mean) * (it - mean) } / scores.size
            val std = sqrt(variance)
            if (std <= 1e-6) return true
            val zScore = (topScore - mean) / std
            return zScore >= minZ
        }
    }
}
