package com.ttokttok.application.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** 푸시 문장(각 서비스)을 바꾸면 여기와 PushTextEn 도 함께 고친다 */
class PushTextEnTest {
    @Test
    fun `서버가 만든 문장만 영어로 바꾸고 이름과 사람이 쓴 글은 그대로 둔다`() {
        // 템플릿, 한국어 제목, 한국어 본문, 영어 제목, 영어 본문
        listOf(
            listOf("ATTENDANCE_CHANGED", "[가] 하늘", "하늘 학생이 등원했어요 (지각)", "[가] 하늘", "하늘 has checked in (late)"),
            listOf("ATTENDANCE_CHANGED", "[가] 하늘", "하늘 학생이 하원했어요 → 집", "[가] 하늘", "하늘 has checked out → 집"),
            listOf("ATTENDANCE_MISSING", "미등원 확인 필요: 하늘", "초등 3반 15:00 수업, 11분째 등원 기록 없음 · 나학원에서 14:10에 하원", "Not checked in: 하늘", "초등 3반 15:00 class, no check-in for 11 minutes · left 나학원 at 14:10"),
            listOf("ATTENDANCE_MISSING", "[가] 하늘 아직 등원하지 않았어요", "15:00에 시작한 수업에 11분째 등원 기록이 없어요. 확인해 주세요.", "[가] 하늘 hasn't checked in yet", "No check-in for 11 minutes since the 15:00 class started. Please check."),
            listOf("NOTICE_PUBLISHED", "[가] 알림장", "내일 준비물", "[가] Notice", "내일 준비물"),
            listOf("NOTICE_RESEND", "[가] 공지", "아직 확인하지 않은 소식이 있어요: 휴원 안내", "[가] Announcement", "You have an unread notice: 휴원 안내"),
            listOf("NOTICE_SCHEDULED_SENT", "[가] 예약 알림장 발송", "준비물 — 1명에게 보냈어요", "[가] Scheduled notice sent", "준비물 — sent to 1 student"),
            listOf("EVENT_NEW", "[가] 행사", "소풍 — 10/5(월) 14:00까지 참석 여부를 알려 주세요", "[가] Event", "소풍 — please RSVP by Mon, Oct 5, 14:00"),
            listOf("EVENT_NEW", "[가] 행사", "소풍 (10/5(월) 14:00)", "[가] Event", "소풍 (Mon, Oct 5, 14:00)"),
            listOf("EVENT_RSVP_REMINDER", "[가] 행사", "소풍 참석 여부 응답이 12/6(일) 09:00에 마감돼요", "[가] Event", "RSVP for 소풍 closes Sun, Dec 6, 09:00"),
            listOf("EVENT_CANCELED", "[가] 행사", "소풍 행사가 취소되었어요", "[가] Event", "소풍 has been canceled"),
            listOf("EVENT_UPDATED", "[가] 행사", "소풍 일정이 변경되었어요 (10/5(월) 14:00)", "[가] Event", "소풍 has been rescheduled (Mon, Oct 5, 14:00)"),
            listOf("EVENT_AUTO_REMINDED", "행사 응답 독촉 안내", "소풍 — 미응답 3명에게 독촉을 보냈어요", "RSVP reminder sent", "소풍 — reminded 3 students with no response"),
            listOf("CHAT_MESSAGE", "[하늘] 학부모 메시지", "안녕하세요", "[하늘] Message from parent", "안녕하세요"),
            listOf("CHAT_CONSULT_BOOKED", "상담 예약이 들어왔어요", "10월 5일(월) 14:00 · 하늘 보호자 — 진로 상담", "New consultation booking", "Mon, Oct 5, 14:00 · 하늘's guardian — 진로 상담"),
            listOf("CHAT_CONSULT_BOOKED", "상담 예약이 들어왔어요", "10월 5일(월) 14:00 ·  보호자", "New consultation booking", "Mon, Oct 5, 14:00 · a guardian"),
            listOf("CHAT_CONSULT_CANCELED", "상담이 취소되었어요", "10월 5일(월) 14:00 이선생 선생님 상담이 취소되었습니다 (출장)", "Consultation canceled", "Your Mon, Oct 5, 14:00 consultation with 이선생 has been canceled (출장)"),
            listOf("CHAT_CONSULT_CANCELED", "상담 예약이 취소되었어요", "10월 5일(월) 14:00 · 하늘 보호자가 예약을 취소했습니다", "Consultation booking canceled", "Mon, Oct 5, 14:00 · canceled by 하늘's guardian"),
            listOf("ABSENCE_REQUEST", "[하늘] 지각 사전 신청", "2026-10-05 · 병원", "[하늘] Late arrival request", "2026-10-05 · 병원"),
            listOf("ABSENCE_REQUEST_ACK", "[가] 결석 신청 확인", "하늘 2026-10-05 결석 신청을 선생님이 확인했어요", "[가] Absence request confirmed", "The teacher confirmed 하늘's absence request for 2026-10-05"),
            listOf("SURVEY_REMINDER", "[가] 설문 참여 부탁드려요", "급식 설문", "[가] Please take our survey", "급식 설문"),
            listOf("ALBUM_NEW", "[가] 새 앨범", "소풍 · 사진·영상 12개", "[가] New album", "소풍 · 12 photos/videos"),
            listOf("PAYMENT_INVOICE", "[가] 10월 수강료 납부 안내", "하늘 · 150,000원 · 납부기한 10/5", "[가] Invoice: 10월 수강료", "하늘 · ₩150,000 · due Oct 5"),
            listOf("PAYMENT_REMINDER", "[가] 납부기한이 3일 지났어요", "하늘 · 10월 수강료 150,000원 (기한 10/5)", "[가] Payment is 3 days overdue", "하늘 · 10월 수강료 ₩150,000 (due Oct 5)"),
            listOf("SHUTTLE_DEPARTED", "[1호차] 셔틀이 출발했어요", "앱에서 셔틀 위치와 도착 예정 시간을 확인할 수 있어요", "[1호차] The shuttle has departed", "Check the shuttle's location and estimated arrival in the app"),
            listOf("SHUTTLE_ARRIVING", "[1호차] 셔틀이 곧 도착해요", "정문 정류장에 약 1분 뒤 도착 예정이에요", "[1호차] The shuttle is arriving soon", "Arriving at 정문 in about 1 minute"),
            listOf("STAFF_MEMO", "교직원 공지: 소방 점검", "마감 2026-10-05", "Staff memo: 소방 점검", "Due 2026-10-05"),
            listOf("SUBSCRIPTION_PAYMENT_FAILED", "[똑똑] 구독 결제에 실패했어요", "한도 초과", "[Ttokttok] Subscription payment failed", "한도 초과"),
            listOf("SUPPORT_REPLY", "[운영팀] 문의에 답변이 달렸어요", "로그인 문의", "[Support] Your ticket has a reply", "로그인 문의"),
            listOf("COMMUNITY_REPORT_RESOLVED", "커뮤니티", "신고하신 내용의 검토가 끝났습니다", "Community", "We've finished reviewing your report"),
            listOf("UNKNOWN", "모르는 제목", "모르는 본문", "모르는 제목", "모르는 본문"),
        ).forEach { (template, title, body, titleEn, bodyEn) ->
            PushTextEn.translate(template, title, body) shouldBe PushTextEn.Text(titleEn, bodyEn)
        }
    }
}
