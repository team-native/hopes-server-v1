package kr.hs.gsm.hopes.ai

import com.fasterxml.jackson.databind.JsonNode
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import kotlin.math.sqrt

/** 메모리가 작은 서버에서 로컬 PyTorch 대신 Gemini로 임베딩한다. */
@Service
@ConditionalOnProperty(name = ["hopes.ai.embedding-provider"], havingValue = "gemini")
class GeminiEmbeddingModel(
    @Value("\${hopes.ai.gemini-api-key}") private val apiKey: String,
    @Value("\${hopes.ai.embedding-model}") private val model: String,
    @Value("\${hopes.ai.embedding-dimensions:768}") private val dimensions: Int = 768,
    @Value("\${hopes.ai.embedding-batch-size:4}") private val batchSize: Int = 4,
    @Value("\${hopes.ai.embedding-base-url:https://generativelanguage.googleapis.com/v1beta}") baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    @Value("\${hopes.ai.embedding-min-interval-ms:750}") private val minimumIntervalMs: Long = 750,
) : EmbeddingModel {
    private val rateLock = Any()
    private var nextRequestAt: Long? = null

    private fun awaitSlot(requests: Int) = synchronized(rateLock) {
        val remaining = nextRequestAt?.minus(System.nanoTime()) ?: 0L
        if (remaining > 0) Thread.sleep(remaining / 1_000_000, (remaining % 1_000_000).toInt())
        // 배치 API도 입력 문서 수만큼 무료 RPM을 소비하므로 문서 수에 비례해 간격을 둔다.
        nextRequestAt = System.nanoTime() + minimumIntervalMs * requests * 1_000_000
    }
    private val rest = RestClient.builder().baseUrl(baseUrl)
        .requestFactory(SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(5_000)
            setReadTimeout(60_000)
        })
        .defaultHeader("x-goog-api-key", apiKey)
        .build()

    override fun embed(texts: List<String>, taskType: String): List<DoubleArray> {
        if (texts.isEmpty()) return emptyList()
        require(apiKey.isNotBlank()) { "Gemini 임베딩 키가 필요합니다" }
        require(batchSize in 1..100 && dimensions in 1..3072) { "임베딩 배치·차원 설정이 올바르지 않습니다" }
        require(minimumIntervalMs in 0..60_000) { "임베딩 호출 간격이 올바르지 않습니다" }
        require(taskType in setOf("RETRIEVAL_DOCUMENT", "RETRIEVAL_QUERY")) { "지원하지 않는 임베딩 작업입니다" }
        val name = model.removePrefix("models/")
        return texts.chunked(batchSize).flatMap { batch ->
            val requests = batch.map { text -> mapOf(
                "model" to "models/$name",
                "content" to mapOf("parts" to listOf(mapOf("text" to text))),
                "taskType" to taskType,
                "outputDimensionality" to dimensions,
            ) }
            awaitSlot(batch.size)
            val response = rest.post().uri("/models/{model}:batchEmbedContents", name)
                .contentType(MediaType.APPLICATION_JSON).body(mapOf("requests" to requests))
                .retrieve().body(JsonNode::class.java)
                ?: error("Gemini 임베딩 응답이 비어 있습니다")
            val embeddings = response["embeddings"]
            check(embeddings != null && embeddings.isArray && embeddings.size() == batch.size) {
                "Gemini 임베딩 개수가 일치하지 않습니다"
            }
            embeddings.map { embedding ->
                val values = embedding["values"]
                check(values != null && values.isArray && values.size() == dimensions &&
                    values.all { it.isNumber && it.asDouble().isFinite() }) { "임베딩 벡터 형식이 올바르지 않습니다" }
                val vector = DoubleArray(dimensions) { values[it].asDouble() }
                val norm = sqrt(vector.sumOf { it * it })
                check(norm.isFinite() && norm > 0) { "임베딩 벡터를 정규화할 수 없습니다" }
                DoubleArray(dimensions) { vector[it] / norm }
            }
        }
    }
}
