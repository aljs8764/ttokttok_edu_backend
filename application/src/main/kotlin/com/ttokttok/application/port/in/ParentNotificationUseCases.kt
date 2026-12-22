package com.ttokttok.application.port.`in`

import com.ttokttok.domain.common.UserId
import java.time.Instant
import java.util.UUID

/** PAR-002 학부모 알림 센터 — 앱 푸시로 보낸 알림 모아 보기 (최근 90일) */
interface ParentNotificationUseCase {
    /** 최신순. before = 앞 페이지 마지막 항목의 id */
    fun list(parent: UserId, before: UUID?, limit: Int): List<ParentNotificationView>
    fun unreadCount(parent: UserId): Int
    /** upTo 이하(그 알림과 그보다 오래된 것)를 읽음으로. 화면을 연 뒤 새로 온 알림은 안 읽음으로 남는다 */
    fun markRead(parent: UserId, upTo: UUID)
    /** 90일 지난 알림 삭제 (워커) */
    fun purge(now: Instant): Int
}

data class ParentNotificationView(
    val id: UUID,
    /** 푸시 data 의 type 과 같다 (attendance·notice·event·chat …) */
    val type: String,
    val title: String,
    val body: String,
    /** 푸시 data 그대로 — 앱이 푸시를 눌렀을 때와 같은 화면으로 이동한다 */
    val data: Map<String, String>,
    val read: Boolean,
    val createdAt: Instant,
)
