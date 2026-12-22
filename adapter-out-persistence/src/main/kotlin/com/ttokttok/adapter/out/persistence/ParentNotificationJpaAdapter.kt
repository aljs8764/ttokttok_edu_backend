package com.ttokttok.adapter.out.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.ttokttok.adapter.out.persistence.entity.ParentNotificationEntity
import com.ttokttok.adapter.out.persistence.repository.ParentNotificationJpaRepository
import com.ttokttok.application.port.`in`.ParentNotificationView
import com.ttokttok.application.port.out.ParentNotificationPort
import com.ttokttok.domain.common.InstitutionId
import com.ttokttok.domain.common.UserId
import com.ttokttok.domain.common.Uuid7
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** PAR-002 학부모 알림 센터 */
@Component
class ParentNotificationJpaAdapter(
    private val repo: ParentNotificationJpaRepository,
    private val q: JpaQueries,
    private val crypto: FieldCrypto,
) : ParentNotificationPort {
    private val json: ObjectMapper = jacksonObjectMapper()

    data class PayloadV1(val title: String, val body: String, val data: Map<String, String>)

    override fun add(institutionId: InstitutionId, users: Collection<UserId>, title: String, body: String, data: Map<String, String>, occurredAt: Instant) {
        if (users.isEmpty()) return
        val payload = crypto.encrypt(json.writeValueAsString(PayloadV1(title, body, data)))
        users.distinct().forEach {
            q.persist(
                ParentNotificationEntity(
                    id = Uuid7.next(occurredAt.toEpochMilli()), userId = it.value, institutionId = institutionId.value,
                    type = data["type"] ?: "etc", payloadEnc = payload, createdAt = occurredAt,
                ),
            )
        }
    }

    override fun list(user: UserId, before: UUID?, limit: Int): List<ParentNotificationView> {
        val p = params("u" to user.value)
        val cursor = if (before != null) { p["before"] = before; " and n.id < :before" } else ""
        return q.jpql(
            "select n from ParentNotificationEntity n where n.userId = :u$cursor order by n.id desc",
            ParentNotificationEntity::class.java, p, limit = limit,
        ).map { n ->
            val payload = json.readValue<PayloadV1>(crypto.decrypt(n.payloadEnc))
            ParentNotificationView(n.id, n.type, payload.title, payload.body, payload.data, n.readAt != null, n.createdAt)
        }
    }

    override fun unreadCount(user: UserId): Int = repo.countByUserIdAndReadAtIsNull(user.value).toInt()

    override fun markRead(user: UserId, upTo: UUID, now: Instant) {
        repo.markRead(user.value, upTo, now)
    }

    override fun purgeBefore(before: Instant): Int = repo.purgeBefore(before)
}
