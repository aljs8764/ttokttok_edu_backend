package com.ttokttok.application.service

import com.ttokttok.application.port.`in`.ChurnPolicy
import com.ttokttok.application.port.`in`.ChurnReason
import com.ttokttok.application.port.out.ChurnSignal
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID

class ChurnScoreTest {
    private fun signal(absentRecent: Int = 0, unread: Int = 0, overdue: Int = 0) = ChurnSignal(
        studentId = UUID.randomUUID(), studentName = "가", classroomNames = emptyList(),
        scheduledRecent = 10, absentRecent = absentRecent, scheduledBefore = 10, absentBefore = 0,
        noticesRecent = 10, noticesUnread = unread, pausedRecently = false, overdueInvoices = overdue,
        lastCounselOn = null, counselMentionsWithdraw = false,
    )
    private fun score(s: ChurnSignal, p: ChurnPolicy = ChurnPolicy()) = OwnerDashboardService.score(s, p)

    @Test
    fun `기본 기준 - 결석 3회와 결석률 20%p 상승이면 40점, 하나만으로 모자라면 목록에 없다`() {
        score(signal(absentRecent = 3))!!.let {
            it.score shouldBe 40
            it.reasons shouldBe listOf("ABSENCE_UP")
        }
        score(signal(absentRecent = 2)) shouldBe null
        score(signal(unread = 7)) shouldBe null
        score(signal(unread = 7, overdue = 1))!!.score shouldBe 45
    }

    @Test
    fun `기관 기준 - 횟수·비율·점수·징후를 바꾸면 그대로 따른다`() {
        score(signal(absentRecent = 3), ChurnPolicy(minAbsences = 4)) shouldBe null
        score(signal(absentRecent = 3), ChurnPolicy(absenceRisePct = 40)) shouldBe null
        score(signal(unread = 5), ChurnPolicy(threshold = 25, unreadPct = 50))!!.score shouldBe 25
        score(signal(unread = 7, overdue = 1), ChurnPolicy(reasons = setOf(ChurnReason.UNREAD, ChurnReason.ABSENCE_UP))) shouldBe null
    }
}
