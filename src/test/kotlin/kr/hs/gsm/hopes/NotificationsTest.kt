package kr.hs.gsm.hopes

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kr.hs.gsm.hopes.domain.User
import kr.hs.gsm.hopes.domain.UserRepository
import kr.hs.gsm.hopes.domain.UserRole
import kr.hs.gsm.hopes.feature.NotificationService
import kr.hs.gsm.hopes.security.AccessTokenService
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit

@SpringBootTest(properties = [
    "hopes.ai.enabled=false",
    "hopes.mail.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:notifications;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
])
@AutoConfigureMockMvc
class NotificationsTest @Autowired constructor(
    private val mvc: MockMvc,
    private val mapper: ObjectMapper,
    private val users: UserRepository,
    private val tokens: AccessTokenService,
    private val jdbc: JdbcTemplate,
    private val service: NotificationService,
) {
    @Test
    fun `activity notifications stay private and announcement unread states are per member`() {
        val owner = token("notification-owner")
        val other = token("notification-other")
        val admin = token("notification-admin", UserRole.ADMIN)
        val inbox = "/api/notifications"
        val adminAnnouncements = "/api/admin/announcements"
        val requestBody = """{"title":"입학 설명회","body":"설명회는 온라인으로 열려요.","category":"ADMISSION"}"""

        mvc.perform(get(inbox)).andExpect(status().isUnauthorized)
        request(post(adminAnnouncements).content(requestBody), owner, 403)
        val notice = request(post(adminAnnouncements).content(requestBody), admin, 201)
        val announcementId = notice["id"].asLong()
        assertEquals("ADMISSION", notice["category"].asText())
        assertEquals(notice, request(get("/api/announcements/$announcementId"), other, 200))

        val chatId = request(post("/api/chats"), owner, 201)["id"].asLong()
        val message = """{"content":"너 누구야?","clientRequestId":"notify-identity"}"""
        repeat(2) {
            request(post("/api/chats/$chatId/messages").content(message), owner, 200)
            request(patch("/api/mypage").content("""{"nickname":"새 닉네임"}"""), owner, 200)
        }
        val firstPage = request(get(inbox).param("size", "2"), owner, 200)
        assertTrue(firstPage["hasNext"].asBoolean())
        assertEquals(listOf("PROFILE", "ANSWER"), firstPage["items"].map { it["type"].asText() })
        val privateAlert = firstPage["items"][1]
        val privateId = privateAlert["id"].asLong()
        assertEquals(chatId, privateAlert["chatId"].asLong())
        assertTrue(privateAlert["announcementId"].isNull)
        request(patch("$inbox/$privateId/read"), other, 404)
        request(delete("$inbox/$privateId"), other, 404)

        val secondPage = request(get(inbox).param("page", "1").param("size", "2"), owner, 200)
        assertFalse(secondPage["hasNext"].asBoolean())
        assertEquals(announcementId, secondPage["items"].single()["announcementId"].asLong())
        assertEquals(3, unread(owner))
        assertEquals(1, unread(other))
        repeat(2) { request(patch("$inbox/$privateId/read"), owner, 204) }
        assertEquals(2, unread(owner))
        request(patch("$inbox/read-all"), owner, 204)
        assertEquals(0, unread(owner))
        assertEquals(1, unread(other))
        val announcementNotificationId = secondPage["items"].single()["id"].asLong()
        request(delete("$inbox/$announcementNotificationId"), owner, 204)
        assertEquals(notice, request(get("/api/announcements/$announcementId"), owner, 200))

        request(delete("/api/chats/$chatId"), owner, 204)
        val remaining = request(get(inbox), owner, 200)["items"].single()
        assertEquals("PROFILE", remaining["type"].asText())
        jdbc.update(
            "UPDATE notifications SET created_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minus(91, ChronoUnit.DAYS)), remaining["id"].asLong(),
        )
        service.purgeExpired()
        assertTrue(request(get(inbox), owner, 200)["items"].isEmpty)
        assertEquals(1, unread(other))
    }

    private fun unread(token: String) =
        request(get("/api/notifications/unread-count"), token, 200)["unreadCount"].asInt()

    private fun token(name: String, role: UserRole = UserRole.USER): String {
        val user = users.saveAndFlush(User(email = "$name@example.invalid", username = name, nickname = name, role = role))
        return tokens.create(user.email, user.tokenVersion)
    }

    private fun request(builder: MockHttpServletRequestBuilder, token: String, code: Int): JsonNode {
        val result = mvc.perform(builder.header("Authorization", "Bearer $token").contentType("application/json"))
            .andExpect(status().`is`(code)).andReturn()
        return if (result.response.contentAsByteArray.isEmpty()) mapper.nullNode()
        else mapper.readTree(result.response.contentAsByteArray)
    }
}
