package com.ttokttok.adapter.`in`.web.api

import com.ttokttok.application.port.`in`.ParentNotificationUseCase
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** PAR-002 학부모 알림 센터 (기관 헤더 불필요 — 여러 기관 알림을 한 목록으로) */
@RestController
@RequestMapping("/api/v1/me/notifications")
class ParentNotificationController(private val notifications: ParentNotificationUseCase) {
    data class ReadRequest(val upTo: UUID)

    /** 최신순. 커서 = 마지막 항목의 id */
    @GetMapping
    fun list(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) before: UUID?,
        @RequestParam(defaultValue = "20") limit: Int,
    ) = notifications.list(jwt.userId(), before, limit).map {
        mapOf(
            "id" to it.id, "type" to it.type, "title" to it.title, "body" to it.body,
            "data" to it.data, "read" to it.read, "createdAt" to it.createdAt,
        )
    }

    @GetMapping("/unread-count")
    fun unreadCount(@AuthenticationPrincipal jwt: Jwt) = mapOf("count" to notifications.unreadCount(jwt.userId()))

    /** upTo 알림과 그보다 오래된 것을 모두 읽음으로 */
    @PostMapping("/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun read(@AuthenticationPrincipal jwt: Jwt, @RequestBody req: ReadRequest) {
        notifications.markRead(jwt.userId(), req.upTo)
    }
}
