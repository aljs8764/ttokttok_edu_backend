package com.ttokttok.application.service

/**
 * SET-007 푸시·알림 센터 문구 영어판.
 *
 * 이벤트는 한국어 제목·본문으로 만들어지고, 보내기 직전([ProcessOutboxService])에 받는 사람의 계정 언어(app_user.locale)가 영어면 여기서 바꾼다.
 * 템플릿마다 서버가 만든 문장 모양만 바꾸고, 사람이 쓴 글(알림장 제목·메시지·사유)과 이름은 그대로 둔다.
 * 맞는 규칙이 없으면 한국어 원문이 나가므로, 푸시 문장을 바꾸거나 새로 만들면 여기 규칙과 PushTextEnTest 도 함께 고칠 것.
 */
object PushTextEn {
    data class Text(val title: String, val body: String)

    fun translate(template: String, title: String, body: String): Text {
        val rules = RULES[template] ?: return Text(title, body)
        return Text(rules.title.translated(title), rules.body.translated(body))
    }

    private class Rule(pattern: String, private val render: (List<String>) -> String) {
        private val regex = Regex(pattern, RegexOption.DOT_MATCHES_ALL)
        fun tryApply(s: String): String? = regex.matchEntire(s)?.let { render(it.groupValues.drop(1)) }
    }

    private class Rules(val title: List<Rule> = emptyList(), val body: List<Rule> = emptyList())

    private fun List<Rule>.translated(s: String): String = firstNotNullOfOrNull { it.tryApply(s) } ?: s

    /** "[기관명] 한국어" → "[기관명] 영어" */
    private fun tagged(ko: String, en: String) = Rule("""\[(.*)] """ + Regex.escape(ko)) { (name) -> "[$name] $en" }
    private fun exact(ko: String, en: String) = Rule(Regex.escape(ko)) { en }

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private val DAYS = mapOf("월" to "Mon", "화" to "Tue", "수" to "Wed", "목" to "Thu", "금" to "Fri", "토" to "Sat", "일" to "Sun")
    private val KINDS = mapOf("결석" to "Absence", "지각" to "Late arrival", "조퇴" to "Early leave")

    private fun date(month: String, day: String): String = (MONTHS.getOrNull(month.toInt() - 1) ?: month) + " $day"
    private fun dateTime(month: String, day: String, dow: String, time: String) = "${DAYS[dow] ?: dow}, ${date(month, day)}, $time"
    private fun count(n: String, one: String, many: String = one + "s") = if (n == "1") "1 $one" else "$n $many"
    private fun kind(ko: String) = KINDS[ko] ?: ko

    /** 행사 "10/5(월) 14:00" · 상담 "10월 5일(월) 14:00" — 그룹 4개(월·일·요일·시각) */
    private const val EVENT_WHEN = """(\d+)/(\d+)\((.)\) (\d\d:\d\d)"""
    private const val CONSULT_WHEN = """(\d+)월 (\d+)일\((.)\) (\d\d:\d\d)"""

    /** 미등원 경고 끝의 " · ○○학원에서 14:10에 하원" (없을 수 있음) */
    private const val PREVIOUS = """(?: · (.+)에서 (\d\d:\d\d)에 하원)?"""
    private fun previous(name: String, at: String) = if (name.isEmpty()) "" else " · left $name at $at"

    private val NOTICE_TITLE = listOf(tagged("알림장", "Notice"), tagged("공지", "Announcement"))
    private val EVENT_TITLE = listOf(tagged("행사", "Event"))
    private val COMMUNITY_TITLE = listOf(exact("커뮤니티", "Community"))

    private val RULES: Map<String, Rules> = mapOf(
        // 등·하원
        "ATTENDANCE_CHANGED" to Rules(body = listOf(
            Rule("""(.+) 학생이 등원했어요 \(지각\)""") { (n) -> "$n has checked in (late)" },
            Rule("""(.+) 학생이 등원했어요""") { (n) -> "$n has checked in" },
            Rule("""(.+?) 학생이 하원했어요 → (.+)""") { (n, to) -> "$n has checked out → $to" },
            Rule("""(.+) 학생이 하원했어요""") { (n) -> "$n has checked out" },
            Rule("""(.+) 학생이 결석 처리되었어요""") { (n) -> "$n was marked absent" },
            Rule("""(.+) 학생이 등원 처리되었어요""") { (n) -> "$n was marked as checked in" },
            Rule("""(.+) 학생이 하원 처리되었어요""") { (n) -> "$n was marked as checked out" },
            Rule("""(.+) 학생의 출결 상태가 변경되었어요""") { (n) -> "$n's attendance status has changed" },
        )),
        "ATTENDANCE_MISSING" to Rules(
            title = listOf(
                Rule("""미등원 확인 필요: (.+)""") { (n) -> "Not checked in: $n" },
                Rule("""\[(.*)] (.+) 아직 등원하지 않았어요""") { (inst, n) -> "[$inst] $n hasn't checked in yet" },
            ),
            body = listOf(
                Rule("""(.*) (\d\d:\d\d) 수업, (\d+)분째 등원 기록 없음$PREVIOUS""") { (cls, at, min, from, left) ->
                    "$cls $at class, no check-in for ${count(min, "minute")}${previous(from, left)}"
                },
                Rule("""(\d\d:\d\d)에 시작한 수업에 (\d+)분째 등원 기록이 없어요$PREVIOUS\. 확인해 주세요\.""") { (at, min, from, left) ->
                    "No check-in for ${count(min, "minute")} since the $at class started${previous(from, left)}. Please check."
                },
            ),
        ),
        // 알림장
        "NOTICE_PUBLISHED" to Rules(title = NOTICE_TITLE),
        "NOTICE_RESEND" to Rules(NOTICE_TITLE, listOf(Rule("""아직 확인하지 않은 소식이 있어요: (.*)""") { (t) -> "You have an unread notice: $t" })),
        "NOTICE_SCHEDULED_SENT" to Rules(
            listOf(tagged("예약 알림장 발송", "Scheduled notice sent")),
            listOf(Rule("""(.*) — (\d+)명에게 보냈어요""") { (t, n) -> "$t — sent to ${count(n, "student")}" }),
        ),
        // 행사
        "EVENT_NEW" to Rules(EVENT_TITLE, listOf(
            Rule("""(.*) — ${EVENT_WHEN}까지 참석 여부를 알려 주세요""") { (t, m, d, w, h) -> "$t — please RSVP by ${dateTime(m, d, w, h)}" },
            Rule("""(.*) \($EVENT_WHEN\)""") { (t, m, d, w, h) -> "$t (${dateTime(m, d, w, h)})" },
        )),
        "EVENT_RSVP_REMINDER" to Rules(EVENT_TITLE, listOf(
            Rule("""(.*) 참석 여부 응답이 ${EVENT_WHEN}에 마감돼요""") { (t, m, d, w, h) -> "RSVP for $t closes ${dateTime(m, d, w, h)}" },
        )),
        "EVENT_CANCELED" to Rules(EVENT_TITLE, listOf(Rule("""(.*) 행사가 취소되었어요""") { (t) -> "$t has been canceled" })),
        "EVENT_UPDATED" to Rules(EVENT_TITLE, listOf(
            Rule("""(.*) 일정이 변경되었어요 \($EVENT_WHEN\)""") { (t, m, d, w, h) -> "$t has been rescheduled (${dateTime(m, d, w, h)})" },
        )),
        "EVENT_AUTO_REMINDED" to Rules(
            listOf(exact("행사 응답 독촉 안내", "RSVP reminder sent")),
            listOf(Rule("""(.*) — 미응답 (\d+)명에게 독촉을 보냈어요""") { (t, n) -> "$t — reminded ${count(n, "student")} with no response" }),
        ),
        // 메시지·상담
        "CHAT_MESSAGE" to Rules(title = listOf(
            tagged("알림장 회신", "Notice reply"), tagged("학부모 메시지", "Message from parent"), tagged("선생님 메시지", "Message from teacher"),
        )),
        "CHAT_CONSULT_BOOKED" to Rules(
            listOf(exact("상담 예약이 들어왔어요", "New consultation booking")),
            listOf(Rule("""$CONSULT_WHEN · (.*?) 보호자( — .*)?""") { (m, d, w, h, n, memo) ->
                "${dateTime(m, d, w, h)} · ${guardianOf(n)}$memo"
            }),
        ),
        "CHAT_CONSULT_CANCELED" to Rules(
            listOf(
                exact("상담이 취소되었어요", "Consultation canceled"),
                exact("상담 예약이 취소되었어요", "Consultation booking canceled"),
            ),
            listOf(
                Rule("""$CONSULT_WHEN · (.*) 보호자가 예약을 취소했습니다""") { (m, d, w, h, n) ->
                    "${dateTime(m, d, w, h)} · canceled by ${guardianOf(n)}"
                },
                Rule("""$CONSULT_WHEN (.*?) 선생님 상담이 취소되었습니다( \(.*\))?""") { (m, d, w, h, teacher, why) ->
                    "Your ${dateTime(m, d, w, h)} consultation with $teacher has been canceled$why"
                },
            ),
        ),
        // 결석·지각·조퇴 신청
        "ABSENCE_REQUEST" to Rules(title = listOf(Rule("""\[(.*)] (결석|지각|조퇴) 사전 신청""") { (n, k) -> "[$n] ${kind(k)} request" })),
        "ABSENCE_REQUEST_ACK" to Rules(
            listOf(Rule("""\[(.*)] (결석|지각|조퇴) 신청 확인""") { (inst, k) -> "[$inst] ${kind(k)} request confirmed" }),
            listOf(Rule("""(.*) (\d{4}-\d\d-\d\d) (결석|지각|조퇴) 신청을 선생님이 확인했어요""") { (n, d, k) ->
                "The teacher confirmed $n's ${kind(k).lowercase()} request for $d"
            }),
        ),
        // 설문·앨범
        "SURVEY_NEW" to Rules(title = listOf(tagged("설문조사", "Survey"))),
        "SURVEY_REMINDER" to Rules(title = listOf(tagged("설문 참여 부탁드려요", "Please take our survey"))),
        "ALBUM_NEW" to Rules(
            listOf(tagged("새 앨범", "New album")),
            listOf(Rule("""(.*) · 사진·영상 (\d+)개""") { (t, n) -> "$t · ${count(n, "photo/video", "photos/videos")}" }),
        ),
        // 납부
        "PAYMENT_INVOICE" to Rules(
            listOf(Rule("""\[(.*?)] (.*) 납부 안내""") { (inst, t) -> "[$inst] Invoice: $t" }),
            listOf(Rule("""(.*) · ([\d,]+)원 · 납부기한 (\d+)/(\d+)""") { (n, won, m, d) -> "$n · ₩$won · due ${date(m, d)}" }),
        ),
        "PAYMENT_REMINDER" to Rules(
            listOf(
                Rule("""\[(.*)] 납부기한이 (\d+)일 남았어요""") { (inst, n) -> "[$inst] Payment due in ${count(n, "day")}" },
                tagged("오늘이 납부기한이에요", "Payment is due today"),
                Rule("""\[(.*)] 납부기한이 (\d+)일 지났어요""") { (inst, n) -> "[$inst] Payment is ${count(n, "day")} overdue" },
            ),
            listOf(Rule("""(.*) ([\d,]+)원 \(기한 (\d+)/(\d+)\)""") { (what, won, m, d) -> "$what ₩$won (due ${date(m, d)})" }),
        ),
        // 셔틀
        "SHUTTLE_DEPARTED" to Rules(
            listOf(tagged("셔틀이 출발했어요", "The shuttle has departed")),
            listOf(exact("앱에서 셔틀 위치와 도착 예정 시간을 확인할 수 있어요", "Check the shuttle's location and estimated arrival in the app")),
        ),
        "SHUTTLE_ARRIVING" to Rules(
            listOf(tagged("셔틀이 곧 도착해요", "The shuttle is arriving soon")),
            listOf(
                Rule("""(.*) 정류장에 약 (\d+)분 뒤 도착 예정이에요""") { (stop, n) -> "Arriving at $stop in about ${count(n, "minute")}" },
                Rule("""(.*) 정류장에 곧 도착 예정이에요""") { (stop) -> "Arriving at $stop shortly" },
            ),
        ),
        // 교직원 공지·운영
        "STAFF_MEMO" to Rules(
            listOf(Rule("""교직원 공지: (.*)""") { (t) -> "Staff memo: $t" }),
            listOf(
                Rule("""마감 (\d{4}-\d\d-\d\d)""") { (d) -> "Due $d" },
                exact("앱에서 확인해 주세요", "Open the app to read it"),
            ),
        ),
        "SUBSCRIPTION_PAYMENT_FAILED" to Rules(
            listOf(exact("[똑똑] 구독 결제에 실패했어요", "[Ttokttok] Subscription payment failed")),
            listOf(exact("카드 정보를 확인해 주세요", "Please check your card details")),
        ),
        "SUPPORT_REPLY" to Rules(title = listOf(exact("[운영팀] 문의에 답변이 달렸어요", "[Support] Your ticket has a reply"))),
        // 커뮤니티
        "COMMUNITY_COMMENT" to Rules(COMMUNITY_TITLE, listOf(exact("내 글에 새 댓글이 달렸습니다", "New comment on your post"))),
        "COMMUNITY_REPLY" to Rules(COMMUNITY_TITLE, listOf(exact("내 댓글에 새 답글이 달렸습니다", "New reply to your comment"))),
        "COMMUNITY_REPORT_RESOLVED" to Rules(COMMUNITY_TITLE, listOf(exact("신고하신 내용의 검토가 끝났습니다", "We've finished reviewing your report"))),
    )

    private fun guardianOf(student: String) = if (student.isBlank()) "a guardian" else "$student's guardian"

    /** List 구조 분해는 5개까지만 있어 여섯 번째를 더한다 (상담 문장) */
    private operator fun List<String>.component6(): String = this[5]
}
