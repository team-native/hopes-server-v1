package kr.hs.gsm.hopes.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException
import org.springframework.web.client.RestClient

class GeminiClientRetryTest {
    private val base = "https://generativelanguage.googleapis.com/v1beta"
    private val builder = RestClient.builder().baseUrl(base)
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = GeminiClient("test-key", "test-model", 640, builder.build())
    private val path = "$base/models/test-model:generateContent"

    @Test
    fun `a temporary Gemini overload retries the same request once`() {
        expect(HttpStatus.SERVICE_UNAVAILABLE)
        server.expect(requestTo(path)).andExpect(method(HttpMethod.POST)).andRespond(withSuccess(
            """{"candidates":[{"content":{"parts":[{"text":"답변"}]}}]}""",
            MediaType.APPLICATION_JSON,
        ))
        assertEquals("답변", client.generate("system", listOf("user" to "question")))
        server.verify()
    }

    @Test
    fun `a second overload propagates the error`() {
        repeat(2) { expect(HttpStatus.SERVICE_UNAVAILABLE) }
        assertThrows(HttpServerErrorException.ServiceUnavailable::class.java) {
            client.generate("system", listOf("user" to "question"))
        }
        server.verify()
    }

    @Test
    fun `a quota error is not retried`() {
        expect(HttpStatus.TOO_MANY_REQUESTS)
        assertThrows(HttpClientErrorException.TooManyRequests::class.java) {
            client.generate("system", listOf("user" to "question"))
        }
        server.verify()
    }

    private fun expect(status: HttpStatus) {
        server.expect(requestTo(path)).andExpect(method(HttpMethod.POST)).andRespond(withStatus(status))
    }
}
