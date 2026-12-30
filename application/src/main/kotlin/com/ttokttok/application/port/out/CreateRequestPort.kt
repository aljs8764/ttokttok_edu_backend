package com.ttokttok.application.port.out

import com.ttokttok.domain.common.InstitutionId
import com.ttokttok.domain.common.UserId
import java.time.Instant
import java.util.UUID

/** 작성 요청의 Idempotency-Key 기록 (알림장·행사·앨범) */
interface CreateRequestPort {
    data class Key(val institutionId: InstitutionId, val userId: UserId, val kind: String, val key: String)

    /** 처음 보는 키면 기록하고 true. 같은 키의 앞 요청이 아직 처리 중이면 끝날 때까지 기다린다 (실패로 끝나면 true) */
    fun claim(key: Key, now: Instant): Boolean
    fun complete(key: Key, resultId: UUID)
    fun resultId(key: Key): UUID?
    fun deleteBefore(before: Instant): Int
}
