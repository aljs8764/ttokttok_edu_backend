package com.ttokttok.application.port.out

import com.ttokttok.application.port.`in`.ParentNotificationView
import com.ttokttok.domain.common.InstitutionId
import com.ttokttok.domain.common.UserId
import java.time.Instant
import java.util.UUID

/** PAR-002 학부모 알림 센터 저장소 */
interface ParentNotificationPort {
    fun add(institutionId: InstitutionId, users: Collection<UserId>, title: String, body: String, data: Map<String, String>, occurredAt: Instant)
    fun list(user: UserId, before: UUID?, limit: Int): List<ParentNotificationView>
    fun unreadCount(user: UserId): Int
    fun markRead(user: UserId, upTo: UUID, now: Instant)
    fun purgeBefore(before: Instant): Int
}
