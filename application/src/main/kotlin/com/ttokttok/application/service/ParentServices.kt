package com.ttokttok.application.service

import com.ttokttok.application.port.`in`.GetMyChildrenQuery
import com.ttokttok.application.port.`in`.GetTimelineQuery
import com.ttokttok.application.port.`in`.ProcessOutboxUseCase
import com.ttokttok.application.port.`in`.RegisterDeviceUseCase
import com.ttokttok.application.port.out.AttendancePort
import com.ttokttok.application.port.out.ClockPort
import com.ttokttok.application.port.out.DestinationPort
import com.ttokttok.application.port.out.DeviceTokenPort
import com.ttokttok.application.port.out.GuardianPort
import com.ttokttok.application.port.out.InstitutionPort
import com.ttokttok.application.port.out.NotificationChannel
import com.ttokttok.application.port.out.NotificationCategory
import com.ttokttok.application.port.out.NotificationLogPort
import com.ttokttok.application.port.out.NotificationSettingPort
import com.ttokttok.application.port.out.NotificationStatus
import com.ttokttok.application.port.out.OutboxPort
import com.ttokttok.application.port.out.ParentNotificationPort
import com.ttokttok.application.port.out.PushMessage
import com.ttokttok.application.port.out.SendAlimtalkPort
import com.ttokttok.application.port.out.SendPushPort
import com.ttokttok.application.port.out.StudentPort
import com.ttokttok.application.port.out.UserLocalePort
import com.ttokttok.domain.attendance.AttendanceChanged
import com.ttokttok.domain.common.DomainEvent
import com.ttokttok.domain.messaging.GuardianMessageRequested
import com.ttokttok.domain.messaging.MessageTemplate
import com.ttokttok.domain.notice.NoticePublished
import com.ttokttok.domain.messaging.ParentPushRequested
import com.ttokttok.domain.messaging.TeacherPushRequested
import com.ttokttok.domain.common.ForbiddenException
import com.ttokttok.domain.common.InstitutionId
import com.ttokttok.domain.common.InvalidInputException
import com.ttokttok.domain.common.StudentId
import com.ttokttok.domain.common.UserId
import com.ttokttok.domain.device.AppFlavor
import com.ttokttok.domain.device.DeviceToken
import com.ttokttok.domain.device.Platform
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

@Service
class GetTimelineService(
    private val guardians: GuardianPort,
    private val students: StudentPort,
    private val institutions: InstitutionPort,
    private val attendance: AttendancePort,
    private val destinations: DestinationPort,
) : GetTimelineQuery {
    @Transactional(readOnly = true)
    override fun timeline(parent: UserId, filter: Set<StudentId>?, before: Instant?, limit: Int): List<GetTimelineQuery.TimelineItem> {
        if (limit !in 1..100) throw InvalidInputException("INVALID_LIMIT", "limit은 1~100입니다")
        val mine = guardians.findLinkedByUser(parent).map { it.studentId }.toSet()
        val targets = if (filter != null) {
            if (!mine.containsAll(filter)) throw ForbiddenException("본인 자녀가 아닙니다")
            filter
        } else mine
        if (targets.isEmpty()) return emptyList()

        val events = attendance.findEvents(targets, before, limit)
        val ss = students.findAllByIds(targets).associateBy { it.id }
        val insts = institutions.findAllByIds(ss.values.map { it.institutionId }.distinct()).associateBy { it.id }
        val days = attendance.findDaysByIds(events.map { it.attendanceDayId }.distinct()).associateBy { it.id }
        val dests = destinations.findAllByIds(events.mapNotNull { it.destinationId }.distinct()).associateBy { it.id }

        return events.map { e ->
            val s = ss.getValue(e.studentId)
            GetTimelineQuery.TimelineItem(
                studentId = s.id, studentName = s.name, childId = s.childId,
                institutionId = s.institutionId, institutionName = insts[s.institutionId]?.name ?: "",
                type = e.type, status = e.toStatus, isLate = days[e.attendanceDayId]?.isLate ?: false,
                destinationName = e.destinationId?.let { dests[it]?.name }, occurredAt = e.occurredAt,
            )
        }
    }
}

@Service
class RegisterDeviceService(private val devices: DeviceTokenPort) : RegisterDeviceUseCase {
    @Transactional
    override fun register(user: UserId, flavor: AppFlavor, platform: Platform, token: String) {
        if (token.isBlank() || token.length > 4096) throw InvalidInputException("INVALID_TOKEN", "FCM 토큰이 올바르지 않습니다")
        devices.upsert(DeviceToken(user, flavor, platform, token))
    }

    @Transactional
    override fun unregister(user: UserId, token: String) {
        if (token.isBlank()) throw InvalidInputException("INVALID_TOKEN", "FCM 토큰이 올바르지 않습니다")
        devices.deleteForUser(user, token)
    }
}

/**
 * Outbox 처리 (app-worker). 실패는 지수 백오프로 최대 [MAX_ATTEMPTS]회 재시도.
 * 한 배치를 한 트랜잭션으로 잠그므로(SKIP LOCKED) 워커를 여러 대 띄워도 중복 발송이 없다.
 */
@Service
class ProcessOutboxService(
    private val outbox: OutboxPort,
    private val guardians: GuardianPort,
    private val devices: DeviceTokenPort,
    private val push: SendPushPort,
    private val alimtalk: SendAlimtalkPort,
    private val logs: NotificationLogPort,
    private val channelSettings: NotificationSettingPort,
    private val noticeRecipients: com.ttokttok.application.port.out.NoticeRecipientPort,
    private val inbox: ParentNotificationPort,
    private val locales: UserLocalePort,
    private val clock: ClockPort,
) : ProcessOutboxUseCase {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    override fun processBatch(limit: Int): Int {
        val now = clock.now()
        val messages = outbox.lockPending(limit, now)
        messages.forEach { m ->
            try {
                // 알림 센터 기록은 첫 시도에서만 — 푸시가 실패해 재시도해도 같은 알림이 두 번 쌓이지 않는다
                handle(m.event, firstTry = m.attempts == 0)
                outbox.markDone(m.id, clock.now())
            } catch (e: Exception) {
                val attempt = m.attempts + 1
                val next = if (attempt >= MAX_ATTEMPTS) null else now.plus(Duration.ofSeconds(5L shl attempt))
                log.warn("outbox {} 처리 실패 (시도 {}): {}", m.id, attempt, e.message)
                outbox.markFailed(m.id, e.message ?: e.javaClass.simpleName, next, clock.now())
            }
        }
        return messages.size
    }

    private fun handle(event: DomainEvent, firstTry: Boolean) = when (event) {
        is AttendanceChanged -> sendAttendancePush(event, firstTry)
        is GuardianMessageRequested -> sendGuardianMessage(event)
        is NoticePublished -> sendNoticePush(event, firstTry)
        is ParentPushRequested -> sendParentPush(event, firstTry)
        is TeacherPushRequested -> sendTeacherPush(event)
        else -> error("처리기가 없는 이벤트: ${event::class.simpleName}")
    }

    private fun sendAttendancePush(e: AttendanceChanged, firstTry: Boolean) {
        if (skippedByInstitution(e.institutionId, NotificationCategory.ATTENDANCE, NotificationChannel.PUSH, TEMPLATE)) return
        val parentIds = guardians.findByStudent(e.studentId).mapNotNull { it.userId }.distinct()
        val data = mapOf(
            "type" to "attendance", "studentId" to e.studentId.value.toString(),
            "status" to e.toStatus.name, "occurredAt" to e.occurredAt.toString(),
        )
        if (firstTry) addToInbox(e.institutionId, TEMPLATE, parentIds, e.pushTitle(), e.pushBody(), data, e.occurredAt)
        val tokens = devices.findByUsers(parentIds, AppFlavor.PARENT)
        if (tokens.isEmpty()) {
            logs.record(e.institutionId, NotificationChannel.PUSH, TEMPLATE, 0, NotificationStatus.SKIPPED, "등록된 학부모 기기 없음", clock.now())
            return
        }
        val r = deliver(TEMPLATE, e.pushTitle(), e.pushBody(), data, tokens)
        logs.record(e.institutionId, NotificationChannel.PUSH, TEMPLATE, r.total, r.status, null, clock.now())
        if (r.shouldRetry) error("푸시 발송 실패")
    }

    /** 알림장·공지 (NTC-001·006·009). FCM 멀티캐스트는 500개 토큰 단위 */
    private fun sendNoticePush(e: NoticePublished, firstTry: Boolean) {
        val template = if (e.isResend) "NOTICE_RESEND" else "NOTICE_PUBLISHED"
        if (skippedByInstitution(e.institutionId, NotificationCategory.NOTICE, NotificationChannel.PUSH, template)) return
        val data = mapOf("type" to "notice", "noticeId" to e.noticeId.value.toString(), "kind" to e.kind.name)
        if (firstTry) addToInbox(e.institutionId, template, e.recipientUserIds, e.pushTitle(), e.pushBody(), data, e.occurredAt)
        val tokens = devices.findByUsers(e.recipientUserIds, AppFlavor.PARENT)
        if (tokens.isEmpty()) {
            logs.record(e.institutionId, NotificationChannel.PUSH, template, 0, NotificationStatus.SKIPPED, "등록된 학부모 기기 없음", clock.now())
            return
        }
        val r = deliver(template, e.pushTitle(), e.pushBody(), data, tokens)
        val delivered = tokens.filter { it.token !in r.invalid }.map { it.userId }.distinct()
        if (r.success > 0) noticeRecipients.markDelivered(e.noticeId, delivered, clock.now())
        logs.record(e.institutionId, NotificationChannel.PUSH, template, r.total, r.status, null, clock.now())
        if (r.shouldRetry) error("알림장 푸시 발송 실패")
    }

    /** 범용 학부모 푸시 (행사 RSVP 요청·독촉·취소 등) */
    private fun sendParentPush(e: ParentPushRequested, firstTry: Boolean) {
        NotificationCategory.ofTemplate(e.template)?.let { if (skippedByInstitution(e.institutionId, it, NotificationChannel.PUSH, e.template)) return }
        if (firstTry) addToInbox(e.institutionId, e.template, e.recipientUserIds, e.title, e.body, e.data, e.occurredAt)
        sendPush(AppFlavor.PARENT, "학부모", e.institutionId, e.template, e.title, e.body, e.data, e.recipientUserIds)
    }

    /** SET-004 기관이 이 알림 종류·채널을 꺼 둔 경우 보내지 않고 로그만 남긴다 */
    private fun skippedByInstitution(institutionId: InstitutionId, category: NotificationCategory, channel: NotificationChannel, template: String): Boolean {
        if (channelSettings.enabled(institutionId, category, channel)) return false
        logs.record(institutionId, channel, template, 0, NotificationStatus.SKIPPED, "기관 알림 설정에서 꺼짐", clock.now())
        return true
    }

    /** 교사 앱 푸시 (예약 알림장 발송 완료·행사 자동 독촉 결과 등 작성자 안내) */
    private fun sendTeacherPush(e: TeacherPushRequested) =
        sendPush(AppFlavor.TEACHER, "교사", e.institutionId, e.template, e.title, e.body, e.data, e.recipientUserIds)

    private fun sendPush(
        flavor: AppFlavor, who: String, institutionId: InstitutionId, template: String,
        title: String, body: String, data: Map<String, String>, userIds: List<UserId>,
    ) {
        val tokens = devices.findByUsers(userIds, flavor)
        if (tokens.isEmpty()) {
            logs.record(institutionId, NotificationChannel.PUSH, template, 0, NotificationStatus.SKIPPED, "등록된 $who 기기 없음", clock.now())
            return
        }
        val r = deliver(template, title, body, data, tokens)
        logs.record(institutionId, NotificationChannel.PUSH, template, r.total, r.status, null, clock.now())
        if (r.shouldRetry) error("푸시 발송 실패: $template")
    }

    private class Delivery(val total: Int, val success: Int, val invalid: Set<String>) {
        val status = when {
            success == total -> NotificationStatus.SENT
            success > 0 -> NotificationStatus.PARTIAL
            else -> NotificationStatus.FAILED
        }

        /** 유효 토큰이 있었는데 전부 실패 → 재시도 대상 */
        val shouldRetry get() = status == NotificationStatus.FAILED && invalid.size < total
    }

    /** 받는 사람의 계정 언어별로 나눠 보내고(SET-007), 못 쓰는 토큰은 지운다. FCM 멀티캐스트는 500개 토큰 단위 */
    private fun deliver(template: String, title: String, body: String, data: Map<String, String>, devicesTo: List<DeviceToken>): Delivery {
        val targets = devicesTo.distinctBy { it.token }
        var success = 0
        val invalid = mutableSetOf<String>()
        byLanguage(template, title, body, targets.map { it.userId }).forEach { (users, text) ->
            targets.filter { it.userId in users }.map { it.token }.chunked(500).forEach { batch ->
                val r = push.send(PushMessage(tokens = batch, title = text.title, body = text.body, data = data))
                success += r.successCount
                invalid += r.invalidTokens
            }
        }
        if (invalid.isNotEmpty()) devices.deleteTokens(invalid)
        return Delivery(targets.size, success, invalid)
    }

    /** 알림 센터에도 푸시와 같은 언어로 남긴다 */
    private fun addToInbox(
        institutionId: InstitutionId, template: String, users: Collection<UserId>,
        title: String, body: String, data: Map<String, String>, occurredAt: Instant,
    ) = byLanguage(template, title, body, users).forEach { (group, text) ->
        inbox.add(institutionId, group, text.title, text.body, data, occurredAt)
    }

    private fun byLanguage(template: String, title: String, body: String, users: Collection<UserId>): List<Pair<Set<UserId>, PushTextEn.Text>> {
        val all = users.toSet()
        val english = locales.englishUsers(all)
        return listOf(
            (all - english) to PushTextEn.Text(title, body),
            english to PushTextEn.translate(template, title, body),
        ).filter { it.first.isNotEmpty() }
    }

    /** 알림톡(대행사가 실패 시 SMS 대체발송) — STU-003/004/005 */
    private fun sendGuardianMessage(e: GuardianMessageRequested) {
        // 알림장 도착 안내만 기관 설정으로 끌 수 있다 (가입·초대 안내는 항상 발송)
        if (e.template == MessageTemplate.NOTICE_NEW && skippedByInstitution(e.institutionId, NotificationCategory.NOTICE, NotificationChannel.ALIMTALK, e.template.code)) return
        val ok = alimtalk.send(e.phone, e.template.code, e.variables)
        logs.record(
            e.institutionId, NotificationChannel.ALIMTALK, e.template.code, 1,
            if (ok) NotificationStatus.SENT else NotificationStatus.FAILED, null, clock.now(),
        )
        if (!ok) error("알림톡 발송 실패: ${e.template.code}")
    }

    companion object {
        const val MAX_ATTEMPTS = 3
        const val TEMPLATE = "ATTENDANCE_CHANGED"
    }
}
