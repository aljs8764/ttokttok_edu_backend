package com.ttokttok.application.service

import com.ttokttok.application.port.`in`.PurgeCreateRequestsUseCase
import com.ttokttok.application.port.out.ClockPort
import com.ttokttok.application.port.out.CreateRequestPort
import com.ttokttok.domain.common.InstitutionId
import com.ttokttok.domain.common.UserId
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID

/**
 * 같은 Idempotency-Key 의 작성 요청을 한 번만 처리한다 (학부모에게 두 번 발송되는 것을 막는다).
 * 기록과 작성이 함께 커밋·롤백되도록 호출하는 쪽의 트랜잭션 안에서 쓴다. 키가 없으면(관리자 웹) 그대로 작성한다.
 */
@Component
class CreateOnce(private val requests: CreateRequestPort, private val clock: ClockPort) {
    fun <T> run(
        institutionId: InstitutionId, actor: UserId, kind: String, idempotencyKey: String?,
        existing: (UUID) -> T, idOf: (T) -> UUID, create: () -> T,
    ): T {
        val value = idempotencyKey?.trim()?.takeIf { it.length in 1..MAX_KEY } ?: return create()
        val key = CreateRequestPort.Key(institutionId, actor, kind, value)
        if (!requests.claim(key, clock.now())) return existing(requests.resultId(key) ?: error("작성 결과가 없는 요청 키입니다"))
        return create().also { requests.complete(key, idOf(it)) }
    }

    private companion object { const val MAX_KEY = 100 }
}

@Service
class PurgeCreateRequestsService(private val requests: CreateRequestPort, private val clock: ClockPort) : PurgeCreateRequestsUseCase {
    @Transactional
    override fun purge(): Int = requests.deleteBefore(clock.now().minus(KEEP))

    private companion object { val KEEP: Duration = Duration.ofDays(7) }
}
