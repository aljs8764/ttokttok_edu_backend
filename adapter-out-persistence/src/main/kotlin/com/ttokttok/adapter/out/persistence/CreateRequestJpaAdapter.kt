package com.ttokttok.adapter.out.persistence

import com.ttokttok.application.port.out.CreateRequestPort
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

@Component
class CreateRequestJpaAdapter(private val q: JpaQueries) : CreateRequestPort {
    private companion object {
        const val WHERE = "where institution_id = :i and user_id = :u and kind = :kind and idempotency_key = :k"
    }

    private fun params(key: CreateRequestPort.Key): Map<String, Any?> =
        mapOf("i" to key.institutionId.value, "u" to key.userId.value, "kind" to key.kind, "k" to key.key)

    override fun claim(key: CreateRequestPort.Key, now: Instant): Boolean = q.update(
        """insert into create_request (institution_id, user_id, kind, idempotency_key, created_at)
           values (:i, :u, :kind, :k, :now) on conflict do nothing""",
        params(key) + ("now" to now),
    ) == 1

    override fun complete(key: CreateRequestPort.Key, resultId: UUID) {
        q.update("update create_request set result_id = :r $WHERE", params(key) + ("r" to resultId))
    }

    override fun resultId(key: CreateRequestPort.Key): UUID? =
        q.row("select result_id from create_request $WHERE", params(key))?.uuidOrNull("result_id")

    override fun deleteBefore(before: Instant): Int =
        q.update("delete from create_request where created_at < :t", mapOf("t" to before))
}
