package kr.hs.gsm.hopes

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kr.hs.gsm.hopes.domain.User
import kr.hs.gsm.hopes.domain.UserRepository
import kr.hs.gsm.hopes.security.AccessTokenService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@SpringBootTest(properties = [
    "hopes.ai.enabled=false",
    "hopes.mail.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:message-likes;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
])
@AutoConfigureMockMvc
class ChatMessageLikesTest @Autowired constructor(
    private val mvc: MockMvc,
    private val mapper: ObjectMapper,
    private val users: UserRepository,
    private val tokens: AccessTokenService,
) {
    @Test
    fun `only the chat owner can like an assistant answer and see the saved state`() {
        val owner = token("like-owner")
        val stranger = token("like-stranger")
        val chat = request(post("/api/chats"), owner, 201)["id"].asLong()
        val otherChat = request(post("/api/chats"), owner, 201)["id"].asLong()
        val response = request(
            post("/api/chats/$chat/messages").content("""{"content":"너 누구야?"}"""), owner, 200,
        )
        val question = response["messages"].first { it["role"].asText() == "USER" }
        val answer = response["messages"].first { it["role"].asText() == "ASSISTANT" }
        val answerId = answer["id"].asLong()
        val likePath = "/api/chats/$chat/messages/$answerId/like"
        assertEquals(false, answer["likedByMe"].booleanValue())
        request(put(likePath), stranger, 404)
        request(put("/api/chats/$otherChat/messages/$answerId/like"), owner, 404)
        request(put("/api/chats/$chat/messages/${question["id"].asLong()}/like"), owner, 404)
        request(put(likePath), owner, 204)
        request(put(likePath), owner, 204)
        assertEquals(true, request(get("/api/chats/$chat"), owner, 200)["messages"].last()["likedByMe"].booleanValue())
        request(delete(likePath), stranger, 404)
        request(delete(likePath), owner, 204)
        request(delete(likePath), owner, 204)
        assertEquals(false, request(get("/api/chats/$chat"), owner, 200)["messages"].last()["likedByMe"].booleanValue())
    }

    private fun token(name: String): String {
        val user = users.saveAndFlush(User(email = "$name@example.invalid", username = name, nickname = name))
        return tokens.create(user.email, user.tokenVersion)
    }

    private fun request(builder: MockHttpServletRequestBuilder, token: String, code: Int): JsonNode {
        val result = mvc.perform(builder.header("Authorization", "Bearer $token").contentType("application/json"))
            .andExpect(status().`is`(code)).andReturn()
        return if (result.response.contentAsByteArray.isEmpty()) mapper.nullNode()
        else mapper.readTree(result.response.contentAsByteArray)
    }
}
