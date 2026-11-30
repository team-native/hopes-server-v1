package kr.hs.gsm.hopes

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kr.hs.gsm.hopes.ai.GeminiEmbeddingModel
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GeminiEmbeddingModelTest {
    @Test
    fun `batches preserve order task types and normalized vectors`() {
        val mapper = ObjectMapper()
        val calls = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/models/gemini-embedding-001:batchEmbedContents") { exchange ->
            assertEquals("test-key", exchange.requestHeaders.getFirst("x-goog-api-key"))
            val body = mapper.readTree(exchange.requestBody)
            calls.add(body)
            val vectors = body["requests"].map { request ->
                val n = request["content"]["parts"][0]["text"].asText().toDouble()
                mapOf("values" to listOf(n, 1.0, 0.0))
            }
            val bytes = mapper.writeValueAsBytes(mapOf("embeddings" to vectors))
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val model = GeminiEmbeddingModel("test-key", "gemini-embedding-001", 3, 2, "http://127.0.0.1:${server.address.port}", 0)
            val result = model.embed(listOf("1", "2", "3"), "RETRIEVAL_DOCUMENT")
            assertEquals(listOf(2, 1), calls.map { it["requests"].size() })
            assertEquals(3, result.size)
            result.forEachIndexed { index, vector ->
                assertEquals(1.0, vector.sumOf { it * it }, 1e-12)
                assertEquals((index + 1).toDouble(), vector[0] / vector[1], 1e-12)
            }
            assertTrue(calls.all { it["requests"].all { r -> r["taskType"].asText() == "RETRIEVAL_DOCUMENT" } })
            model.embed(listOf("1"), "RETRIEVAL_QUERY")
            assertEquals("RETRIEVAL_QUERY", calls.last()["requests"][0]["taskType"].asText())
            assertTrue(model.embed(emptyList(), "RETRIEVAL_QUERY").isEmpty())
        } finally { server.stop(0) }
    }

    @Test
    fun `invalid vectors never enter the retrieval index`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var response = """{"embeddings":[{"values":[0,0,0]}]}"""
        server.createContext("/") { exchange ->
            exchange.requestBody.readAllBytes()
            val bytes = response.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val model = GeminiEmbeddingModel("test", "gemini-embedding-001", 3, 2, "http://127.0.0.1:${server.address.port}", 0)
            for (bad in listOf(
                """{"embeddings":[{"values":[0,0,0]}]}""",
                """{"embeddings":[{"values":[1,2]}]}""",
                """{"embeddings":[]}""",
                """{"embeddings":[{"values":["invalid",1,2]}]}""",
            )) {
                response = bad
                assertThrows(IllegalStateException::class.java) { model.embed(listOf("question"), "RETRIEVAL_QUERY") }
            }
        } finally { server.stop(0) }
    }
}
