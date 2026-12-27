package com.ttokttok.application.service

import com.ttokttok.application.port.`in`.UiLocale
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ServerTextEnTest {
    @Test
    fun `숫자와 이름이 낀 문장을 바꾸고 입력값은 그대로 둔다`() {
        listOf(
            "* 표시는 필수입니다. 예시 행은 지우고 입력하세요. (최대 1000 행)" to "* marks required columns. Delete the sample row before filling this in. (up to 1000 rows)",
            "등록되지 않은 반: 없는반" to "Class not registered: 없는반",
            "파일 내 2행과 중복" to "Duplicate of row 2 in this file",
            "로그인 실패 120회 (성공 3회) — 무차별 대입 시도 의심" to "120 failed sign-ins (3 succeeded) — possible brute-force attempt",
            "가나학원: 요청 900건, 평소(30건)의 30.0배" to "가나학원: 900 requests, 30.0x the usual (30)",
            "가나학원: 서버 오류 12건 / 요청 100건 (12%)" to "가나학원: 12 server errors / 100 requests (12%)",
            "가나학원: 요청 제한(429) 25건" to "가나학원: 25 rate-limited requests (429)",
            "가나학원: 3일 동안 사용 기록 없음 — 이탈 위험, 연락 권장" to "가나학원: no activity for 3 days — churn risk, consider reaching out",
            "사전에 없는 말" to "사전에 없는 말",
        ).forEach { (ko, en) ->
            UiLocale.EN.text(ko) shouldBe en
            UiLocale.KO.text(ko) shouldBe ko
        }
    }

    @Test
    fun `업로드 템플릿의 영어 열 이름은 서로 다르다`() {
        val english = StudentImportService.HEADERS.map { UiLocale.EN.text(it) }
        english.toSet() shouldHaveSize StudentImportService.HEADERS.size
        english.intersect(StudentImportService.HEADERS.toSet()) shouldHaveSize 0
    }
}
