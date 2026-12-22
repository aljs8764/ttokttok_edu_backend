package com.ttokttok.application.service

import com.ttokttok.application.port.`in`.ParentNotificationUseCase
import com.ttokttok.application.port.`in`.ParentNotificationView
import com.ttokttok.application.port.out.ClockPort
import com.ttokttok.application.port.out.ParentNotificationPort
import com.ttokttok.domain.common.InvalidInputException
import com.ttokttok.domain.common.UserId
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** PAR-002 학부모 알림 센터. 기록은 푸시를 보내는 ProcessOutboxService 가 한다 */
@Service
class ParentNotificationService(
    private val notifications: ParentNotificationPort,
    private val clock: ClockPort,
) : ParentNotificationUseCase {
    @Transactional(readOnly = true)
    override fun list(parent: UserId, before: UUID?, limit: Int): List<ParentNotificationView> {
        if (limit !in 1..100) throw InvalidInputException("INVALID_LIMIT", "limit은 1~100입니다")
        return notifications.list(parent, before, limit)
    }

    @Transactional(readOnly = true)
    override fun unreadCount(parent: UserId): Int = notifications.unreadCount(parent)

    @Transactional
    override fun markRead(parent: UserId, upTo: UUID) = notifications.markRead(parent, upTo, clock.now())

    @Transactional
    override fun purge(now: Instant): Int = notifications.purgeBefore(now.minus(RETENTION))

    private companion object {
        val RETENTION: Duration = Duration.ofDays(90)
    }
}
