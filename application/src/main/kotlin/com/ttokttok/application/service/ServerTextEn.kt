package com.ttokttok.application.service

import com.ttokttok.application.port.`in`.UiLocale

/**
 * SET-007 서버가 만드는 문구의 영어판: 엑셀(원생 업로드 템플릿·오류 행, 행사 참석 명단, 통계 리포트), 업로드 행 오류, 사용량 이상 경고.
 *
 * 저장은 한국어로 하고 내려보낼 때 요청 언어에 맞춰 바꾼다. 이름·반 이름 등 입력 데이터는 그대로 둔다.
 * 사전에 없으면 한국어 원문이 나간다. 오류 응답은 ErrorMessagesEn, 푸시는 [PushTextEn].
 * 출석부(ATT-004)와 납입증명서는 국내 제출 서류라 번역하지 않는다.
 */
object ServerTextEn {
    fun translate(ko: String): String {
        EXACT[ko]?.let { return it }
        for ((regex, render) in PATTERNS) regex.matchEntire(ko)?.let { return render(it.groupValues.drop(1)) }
        return ko
    }

    private val EXACT = mapOf(
        // 원생 업로드 템플릿 (열 이름은 StudentImportService.HEADERS — 영어 템플릿을 그대로 올릴 수 있어야 하므로 서로 달라야 한다)
        "원생등록" to "Students", "이름*" to "Name*", "생년월일*" to "Birth date*", "반명*" to "Class name*",
        "보호자 연락처*" to "Guardian phone*", "보호자 관계" to "Guardian relation", "학년" to "Grade", "메모" to "Memo",
        "홍길동" to "Jane Kim", "초등 3반" to "Class 3", "모" to "Mother", "초3" to "Grade 3",
        "생년월일 형식: YYYY-MM-DD" to "Birth date format: YYYY-MM-DD",
        "반명은 등록된 반 이름과 정확히 같아야 합니다" to "Class name must exactly match a registered class",
        "(아직 등록된 반이 없습니다)" to "(no classes registered yet)",
        // 업로드 행 오류
        "오류행" to "Errors", "행 번호" to "Row", "항목" to "Column", "오류 내용" to "Error",
        "필수값 누락" to "Required", "50자 이내" to "Must be 50 characters or fewer", "미래 날짜" to "Date is in the future",
        "이미 등록된 원생입니다" to "This student is already registered",
        // 행사 참석 명단
        "참석 명단" to "RSVP list", "학생명" to "Student", "반" to "Class", "응답" to "Response", "사유" to "Reason",
        "응답 시각" to "Responded at", "응답자" to "Responded by", "참석" to "Attending", "불참" to "Not attending", "미응답" to "No response",
        "(알 수 없음)" to "(unknown)",
        // 통계 리포트
        "리포트" to "Report", "기간" to "Period", "생성" to "Generated", "기간 KPI" to "Period KPIs", "기간별 KPI" to "KPIs by period",
        "구분" to "Metric", "값" to "Value", "예정 인원(연인원)" to "Scheduled (student-days)", "출석" to "Present", "지각" to "Late",
        "조퇴" to "Left early", "결석" to "Absent", "등원율" to "Attendance rate", "지각률(출석 대비)" to "Late rate (of present)", "결석률" to "Absence rate",
        "발송 알림장 수" to "Notices sent", "알림장 평균 열람률" to "Average notice read rate", "날짜" to "Date", "예정" to "Scheduled",
        "발송 알림장" to "Notices sent", "열람률" to "Read rate", "반별 비교" to "Class comparison", "반별 성과 비교" to "Class comparison",
        "재원생" to "Students", "알림장 열람률" to "Notice read rate", "재원 현황" to "Enrollment", "상태" to "Status", "인원" to "Count",
        "재원" to "Enrolled", "휴원" to "On leave", "퇴원" to "Withdrawn", "학년(재원생)" to "Grade (enrolled)", "미지정" to "Not set",
        "월" to "Month", "신규" to "New", "순증감" to "Net change", "퇴원 사유" to "Withdrawal reason",
        "이사" to "Moving", "성적" to "Grades", "타 학원 이동" to "Another academy", "시간표" to "Schedule", "비용" to "Cost", "졸업" to "Graduation", "기타" to "Other",
    )

    private fun rule(pattern: String, render: (List<String>) -> String) = Regex(pattern) to render

    private val PATTERNS: List<Pair<Regex, (List<String>) -> String>> = listOf(
        rule("""\* 표시는 필수입니다\. 예시 행은 지우고 입력하세요\. \(최대 (\d+) 행\)""") { (n) ->
            "* marks required columns. Delete the sample row before filling this in. (up to $n rows)"
        },
        rule("""YYYY-MM-DD 형식이 아닙니다: (.*)""") { (v) -> "Not in YYYY-MM-DD format: $v" },
        rule("""등록되지 않은 반: (.*)""") { (v) -> "Class not registered: $v" },
        rule("""연락처 형식 오류: (.*)""") { (v) -> "Invalid phone number: $v" },
        rule("""파일 내 (\d+)행과 중복""") { (n) -> "Duplicate of row $n in this file" },
        // 사용량 이상 경고 (UsageServices)
        rule("""로그인 실패 (\d+)회 \(성공 (\d+)회\) — 무차별 대입 시도 의심""") { (f, s) ->
            "$f failed sign-ins ($s succeeded) — possible brute-force attempt"
        },
        rule("""(.*): 요청 (\d+)건, 평소\((\d+)건\)의 ([\d.]+)배""") { (name, n, base, x) -> "$name: $n requests, ${x}x the usual ($base)" },
        rule("""(.*): 서버 오류 (\d+)건 / 요청 (\d+)건 \((\d+)%\)""") { (name, e, n, p) -> "$name: $e server errors / $n requests ($p%)" },
        rule("""(.*): 권한 거부\(401·403\) (\d+)건 — 만료 토큰 반복·권한 밖 접근 확인""") { (name, n) ->
            "$name: $n denied requests (401/403) — check for expired-token retries or unauthorized access"
        },
        rule("""(.*): 요청 제한\(429\) (\d+)건""") { (name, n) -> "$name: $n rate-limited requests (429)" },
        rule("""(.*): 3일 동안 사용 기록 없음 — 이탈 위험, 연락 권장""") { (name) -> "$name: no activity for 3 days — churn risk, consider reaching out" },
    )
}

internal fun UiLocale.text(ko: String): String = if (this == UiLocale.EN) ServerTextEn.translate(ko) else ko
