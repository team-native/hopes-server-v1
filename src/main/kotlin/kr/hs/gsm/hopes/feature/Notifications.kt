package kr.hs.gsm.hopes.feature

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kr.hs.gsm.hopes.api.ApiException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.support.GeneratedKeyHolder
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit

enum class NotificationType { ANSWER, PROFILE, ADMISSION, ANNOUNCEMENT }
enum class AnnouncementCategory { ADMISSION, ANNOUNCEMENT }

data class NotificationResponse(
    val id: Long,
    val type: NotificationType,
    val title: String,
    val body: String,
    val read: Boolean,
    val createdAt: Instant,
    val chatId: Long?,
    val announcementId: Long?,
)

data class NotificationsResponse(
    val items: List<NotificationResponse>,
    val page: Int,
    val size: Int,
    val hasNext: Boolean,
)

data class UnreadCountResponse(val unreadCount: Long)

data class AnnouncementResponse(
    val id: Long,
    val category: AnnouncementCategory,
    val title: String,
    val body: String,
    val publishedAt: Instant,
)

data class PublishAnnouncementRequest(
    @field:NotBlank @field:Size(max = 120) val title: String,
    @field:NotBlank @field:Size(max = 10000) val body: String,
    val category: AnnouncementCategory = AnnouncementCategory.ANNOUNCEMENT,
)

@Service
class NotificationService(private val jdbc: JdbcTemplate) {
    private val notificationMapper = RowMapper { row, _ ->
        NotificationResponse(
            row.getLong("id"), NotificationType.valueOf(row.getString("notification_type")),
            row.getString("title"), row.getString("body"), row.getBoolean("is_read"),
            row.getTimestamp("created_at").toInstant(), row.getObject("chat_id", Long::class.javaObjectType),
            row.getObject("announcement_id", Long::class.javaObjectType),
        )
    }

    fun list(email: String, page: Int, size: Int): NotificationsResponse {
        if (page < 0 || size !in 1..100) {
            throw ApiException(HttpStatus.BAD_REQUEST, "페이지는 0 이상, 크기는 1~100 사이여야 합니다")
        }
        val rows = jdbc.query(
            """
            SELECT id, notification_type, title, body, is_read, created_at, chat_id, announcement_id
            FROM notifications WHERE user_id = ?
            ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?
            """.trimIndent(), notificationMapper, userId(email), size + 1, page.toLong() * size,
        )
        return NotificationsResponse(rows.take(size), page, size, rows.size > size)
    }

    fun unreadCount(email: String) = UnreadCountResponse(
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND is_read = FALSE",
            Long::class.javaObjectType, userId(email),
        )!!,
    )

    @Transactional
    fun markRead(email: String, id: Long) {
        val owner = userId(email)
        val changed = jdbc.update(
            "UPDATE notifications SET is_read = TRUE WHERE id = ? AND user_id = ? AND is_read = FALSE",
            id, owner,
        )
        if (changed == 0 && jdbc.queryForList("SELECT id FROM notifications WHERE id = ? AND user_id = ?", id, owner).isEmpty()) {
            throw ApiException(HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다")
        }
    }

    fun markAllRead(email: String) {
        jdbc.update("UPDATE notifications SET is_read = TRUE WHERE user_id = ? AND is_read = FALSE", userId(email))
    }

    fun delete(email: String, id: Long) {
        if (jdbc.update("DELETE FROM notifications WHERE id = ? AND user_id = ?", id, userId(email)) == 0) {
            throw ApiException(HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다")
        }
    }

    fun answerReceived(userId: Long, chatId: Long) {
        insert(userId, NotificationType.ANSWER, "새 답변이 도착했어요", "대화에서 답변을 확인해 보세요.", chatId)
    }

    fun profileUpdated(userId: Long) {
        insert(userId, NotificationType.PROFILE, "프로필을 수정했어요", "수정한 프로필을 확인해 보세요.")
    }

    private fun insert(userId: Long, type: NotificationType, title: String, body: String, chatId: Long? = null) {
        jdbc.update(
            "INSERT INTO notifications (user_id, notification_type, title, body, created_at, chat_id) VALUES (?, ?, ?, ?, ?, ?)",
            userId, type.name, title, body, Timestamp.from(Instant.now()), chatId,
        )
    }

    fun getAnnouncement(id: Long): AnnouncementResponse =
        jdbc.query(
            "SELECT id, category, title, body, published_at FROM announcements WHERE id = ?",
            { row, _ ->
                AnnouncementResponse(
                    row.getLong("id"), AnnouncementCategory.valueOf(row.getString("category")),
                    row.getString("title"), row.getString("body"), row.getTimestamp("published_at").toInstant(),
                )
            }, id,
        ).firstOrNull() ?: throw ApiException(HttpStatus.NOT_FOUND, "공지를 찾을 수 없습니다")

    @Transactional
    fun publish(request: PublishAnnouncementRequest): AnnouncementResponse {
        val publishedAt = Timestamp.from(Instant.now())
        val title = request.title.trim()
        val body = request.body.trim()
        val key = GeneratedKeyHolder()
        jdbc.update({ connection ->
            connection.prepareStatement(
                "INSERT INTO announcements (category, title, body, published_at) VALUES (?, ?, ?, ?)",
                arrayOf("id"),
            ).apply {
                setString(1, request.category.name)
                setString(2, title)
                setString(3, body)
                setTimestamp(4, publishedAt)
            }
        }, key)
        val id = checkNotNull(key.key).toLong()
        val preview = if (body.codePointCount(0, body.length) > 200) {
            body.substring(0, body.offsetByCodePoints(0, 200)) + "…"
        } else body
        jdbc.update(
            """
            INSERT INTO notifications (user_id, notification_type, title, body, created_at, announcement_id)
            SELECT id, ?, ?, ?, ?, ? FROM users
            """.trimIndent(), request.category.name, title, preview, publishedAt, id,
        )
        return getAnnouncement(id)
    }

    @Scheduled(cron = "0 10 4 * * *", zone = "Asia/Seoul")
    fun purgeExpired() {
        val cutoff = Timestamp.from(Instant.now().minus(90, ChronoUnit.DAYS))
        jdbc.update("DELETE FROM notifications WHERE created_at < ?", cutoff)
    }

    private fun userId(email: String): Long =
        jdbc.queryForList("SELECT id FROM users WHERE email = ?", Long::class.javaObjectType, email).firstOrNull()
            ?: throw ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다")
}

@RestController
@RequestMapping("/api/notifications")
@Tag(name = "알림")
@SecurityRequirement(name = "bearerAuth")
class NotificationController(private val notifications: NotificationService) {
    @GetMapping
    @Operation(summary = "내 알림 목록")
    fun list(
        auth: Authentication,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ) = notifications.list(auth.name, page, size)

    @GetMapping("/unread-count")
    @Operation(summary = "내 안 읽은 알림 개수")
    fun unreadCount(auth: Authentication) = notifications.unreadCount(auth.name)

    @PatchMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "내 알림 읽음 처리")
    fun markRead(auth: Authentication, @PathVariable id: Long) = notifications.markRead(auth.name, id)

    @PatchMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "내 알림 모두 읽음 처리")
    fun markAllRead(auth: Authentication) = notifications.markAllRead(auth.name)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "내 알림 삭제")
    fun delete(auth: Authentication, @PathVariable id: Long) = notifications.delete(auth.name, id)
}

@RestController
@Tag(name = "공지")
@SecurityRequirement(name = "bearerAuth")
class AnnouncementController(private val notifications: NotificationService) {
    @GetMapping("/api/announcements/{id}")
    @Operation(summary = "공지 상세 조회")
    fun get(@PathVariable id: Long) = notifications.getAnnouncement(id)

    @PostMapping("/api/admin/announcements")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "운영자 공지 게시 및 현재 회원에게 앱 알림 생성")
    fun publish(@Valid @RequestBody request: PublishAnnouncementRequest) = notifications.publish(request)
}
