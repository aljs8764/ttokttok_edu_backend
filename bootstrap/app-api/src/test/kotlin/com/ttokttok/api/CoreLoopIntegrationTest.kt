package com.ttokttok.api

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ttokttok.adapter.out.notification.RecordingPushSender
import com.ttokttok.application.port.`in`.DailyAttendanceBatchUseCase
import com.ttokttok.application.port.`in`.ProcessOutboxUseCase
import com.ttokttok.application.port.out.ClockPort
import com.ttokttok.application.port.out.SendPushPort
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import java.time.Instant
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * 테스트 기준일 = 지난 월요일. JWT 검증은 실제 시각을 쓰므로 날짜를 고정하면
 * refresh 만료(기준일 + 14일)가 지난 뒤로 로그인이 항상 실패한다.
 */
internal fun lastMonday(): LocalDate = LocalDate.now(ZoneId.of("Asia/Seoul")).with(TemporalAdjusters.previous(DayOfWeek.MONDAY))

/**
 * S1 Core Loop 인수 테스트 (스펙 1장 목표):
 * "교사가 [하원(목적지)]을 누르면 학부모가 즉시 푸시를 받고 타임라인에서 확인한다"
 *
 * 실행 전제: PostgreSQL (TEST_DB_URL, 기본 localhost:5432/ttok_test)
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CoreLoopIntegrationTest {

    @TestConfiguration
    class FixedClockConfig {
        @Bean @Primary
        fun fixedClock(): MutableClock = MutableClock()
    }

    class MutableClock : ClockPort {
        val current = AtomicReference(Instant.now())
        override fun now(): Instant = current.get()
        fun set(date: LocalDate, hour: Int, minute: Int) = current.set(date.atTime(hour, minute).atZone(ZoneId.of("Asia/Seoul")).toInstant())
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var processOutbox: ProcessOutboxUseCase
    @Autowired lateinit var batch: DailyAttendanceBatchUseCase
    @Autowired lateinit var pushPort: SendPushPort

    private val monday = lastMonday()
    private val push get() = pushPort as RecordingPushSender

    // 테스트끼리 데이터가 겹치지 않도록 실행마다 고유 이메일·번호 사용
    private val run = UUID.randomUUID().toString().take(8)
    private val parentPhone = "010" + (10_000_000 + (Math.random() * 89_999_999).toInt())

    @BeforeEach
    fun setUp() {
        clock.set(monday, 14, 0)
        drainOutbox()
        push.sent.clear()
    }

    @Test
    fun `교사 등원·하원 → 학부모 푸시 → 통합 타임라인`() {
        // ── 원장 가입 ──
        val owner = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "똑똑수학학원", "ownerName" to "김원장", "email" to "owner-$run@ttok.dev", "password" to "Passw0rd!"))
            .expect(201)
        val ownerToken = owner["accessToken"].asText()
        val instId = owner["user"]["memberships"][0]["institutionId"].asText()
        owner["user"]["memberships"][0]["role"].asText() shouldBe "OWNER"

        // ── 교사 계정 생성 → 로그인 ──
        val teacher = call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "이선생", "email" to "teacher-$run@ttok.dev", "temporaryPassword" to "Temp1234!", "role" to "TEACHER"))
            .expect(201)
        val teacherId = teacher["userId"].asText()
        val teacherLogin = call(HttpMethod.POST, "/api/v1/auth/login", null, null,
            mapOf("loginId" to "teacher-$run@ttok.dev", "password" to "Temp1234!")).expect(200)
        teacherLogin["user"]["mustChangePassword"].asBoolean() shouldBe true
        val teacherToken = teacherLogin["accessToken"].asText()

        // ── 목적지·반·원생 ──
        val home = call(HttpMethod.POST, "/api/v1/destinations", ownerToken, instId, mapOf("name" to "집", "type" to "HOME")).expect(201)
        val classroom = call(HttpMethod.POST, "/api/v1/classes", ownerToken, instId, mapOf(
            "name" to "초등 3반", "capacity" to 10, "days" to listOf("MONDAY", "WEDNESDAY", "FRIDAY"),
            "startTime" to "15:00", "endTime" to "17:00", "teacherIds" to listOf(teacherId),
        )).expect(201)
        val classId = classroom["id"].asText()
        val student = call(HttpMethod.POST, "/api/v1/students", ownerToken, instId, mapOf(
            "name" to "박하늘", "birthDate" to "2017-03-02", "classroomId" to classId,
            "guardians" to listOf(mapOf("phone" to parentPhone, "relation" to "모", "isPrimary" to true)),
        )).expect(201)
        val studentId = student["id"].asText()
        student["guardians"][0]["linkStatus"].asText() shouldBe "PENDING"

        // 교사는 담당 반 학생만 보고, 생년월일은 마스킹된다
        val roster = call(HttpMethod.GET, "/api/v1/students?classId=$classId", teacherToken, instId, null).expect(200)["items"]
        roster shouldHaveSizeOf 1
        roster[0]["birthDate"].isNull shouldBe true

        // ── 00:05 배치: 월요일 수업이므로 예정 생성 (다른 테스트 데이터도 함께 생성될 수 있음) ──
        batch.generateScheduled(monday)
        call(HttpMethod.GET, "/api/v1/attendance/daily?classId=$classId&date=$monday", teacherToken, instId, null)
            .expect(200)[0]["status"].asText() shouldBe "SCHEDULED"

        // ── 학부모 가입: 같은 번호 → 자녀 자동 연결, 기기 등록 ──
        val parent = call(HttpMethod.POST, "/api/v1/auth/parents", null, null,
            mapOf("name" to "최엄마", "phone" to parentPhone, "password" to "Parent123")).expect(201)
        val parentToken = parent["accessToken"].asText()
        parent["user"]["memberships"][0]["role"].asText() shouldBe "PARENT"
        call(HttpMethod.GET, "/api/v1/me/children", parentToken, null, null).expect(200)[0]["enrollments"][0]["studentId"].asText() shouldBe studentId
        call(HttpMethod.PUT, "/api/v1/me/devices", parentToken, null, mapOf("flavor" to "PARENT", "platform" to "IOS", "token" to "fcm-$run")).expect(204)

        // ── 15:12 등원 (지각 기준 15:10 초과 → 지각) ──
        clock.set(monday, 15, 12)
        val key = "checkin-$run"
        val checkedIn = call(HttpMethod.POST, "/api/v1/attendance/check-in", teacherToken, instId,
            mapOf("studentId" to studentId, "classroomId" to classId), idempotencyKey = key).expect(200)
        checkedIn["status"].asText() shouldBe "IN"
        checkedIn["isLate"].asBoolean() shouldBe true

        // 같은 키로 재전송(네트워크 재시도) → 오류 없이 같은 결과, 이벤트 중복 없음
        call(HttpMethod.POST, "/api/v1/attendance/check-in", teacherToken, instId,
            mapOf("studentId" to studentId, "classroomId" to classId), idempotencyKey = key).expect(200)["status"].asText() shouldBe "IN"
        // 키 없이 다시 누르면 상태 전이 위반
        call(HttpMethod.POST, "/api/v1/attendance/check-in", teacherToken, instId,
            mapOf("studentId" to studentId, "classroomId" to classId)).expect(409)["code"].asText() shouldBe "INVALID_TRANSITION"

        // ── 16:58 하원 → 집 ──
        clock.set(monday, 16, 58)
        val out = call(HttpMethod.POST, "/api/v1/attendance/check-out", teacherToken, instId,
            mapOf("studentId" to studentId, "classroomId" to classId, "destinationId" to home["id"].asText())).expect(200)
        out["status"].asText() shouldBe "OUT"
        out["isEarlyLeave"].asBoolean() shouldBe false
        out["nextDestinationName"].asText() shouldBe "집"

        // ── 워커: Outbox → 푸시 2건 ──
        drainOutbox()
        push.sent shouldHaveSize 2
        push.sent[0].tokens shouldBe listOf("fcm-$run")
        push.sent[0].body shouldContain "등원했어요 (지각)"
        push.sent[1].body shouldBe "박하늘 학생이 하원했어요 → 집"
        push.sent[1].title shouldBe "[똑똑수학학원] 박하늘"

        // ── 학부모 통합 타임라인: 최신순 ──
        val timeline = call(HttpMethod.GET, "/api/v1/me/timeline", parentToken, null, null).expect(200)
        timeline shouldHaveSizeOf 2
        timeline[0]["type"].asText() shouldBe "CHECK_OUT"
        timeline[0]["destinationName"].asText() shouldBe "집"
        timeline[0]["institutionName"].asText() shouldBe "똑똑수학학원"
        timeline[1]["type"].asText() shouldBe "CHECK_IN"
        timeline[1]["isLate"].asBoolean() shouldBe true

        // ── 알림 센터(PAR-002): 푸시로 보낸 2건이 최신순으로, 읽음 처리하면 안 읽음 0 ──
        val inbox = call(HttpMethod.GET, "/api/v1/me/notifications", parentToken, null, null).expect(200)
        inbox shouldHaveSizeOf 2
        inbox[0]["body"].asText() shouldBe "박하늘 학생이 하원했어요 → 집"
        inbox[0]["type"].asText() shouldBe "attendance"
        inbox[0]["data"]["studentId"].asText() shouldBe studentId
        inbox[0]["read"].asBoolean() shouldBe false
        call(HttpMethod.GET, "/api/v1/me/notifications?before=${inbox[0]["id"].asText()}", parentToken, null, null).expect(200) shouldHaveSizeOf 1
        call(HttpMethod.GET, "/api/v1/me/notifications/unread-count", parentToken, null, null).expect(200)["count"].asInt() shouldBe 2
        call(HttpMethod.POST, "/api/v1/me/notifications/read", parentToken, null, mapOf("upTo" to inbox[0]["id"].asText())).expect(204)
        call(HttpMethod.GET, "/api/v1/me/notifications/unread-count", parentToken, null, null).expect(200)["count"].asInt() shouldBe 0

        // ── 데일리 현황 ──
        val daily = call(HttpMethod.GET, "/api/v1/attendance/daily?classId=$classId&date=$monday", teacherToken, instId, null).expect(200)
        daily[0]["status"].asText() shouldBe "OUT"

        // ── SET-007: 학부모 계정 언어가 영어면 푸시와 알림 센터가 영어로, 제목(이름)은 그대로 ──
        call(HttpMethod.PUT, "/api/v1/me/locale", parentToken, null, mapOf("locale" to "en")).expect(200)
        push.sent.clear()
        clock.set(monday.plusDays(2), 15, 0)
        batch.generateScheduled(monday.plusDays(2))
        call(HttpMethod.POST, "/api/v1/attendance/check-in", teacherToken, instId,
            mapOf("studentId" to studentId, "classroomId" to classId)).expect(200)
        drainOutbox()
        val english = push.sent.single { it.tokens == listOf("fcm-$run") }
        english.title shouldBe "[똑똑수학학원] 박하늘"
        english.body shouldBe "박하늘 has checked in"
        call(HttpMethod.GET, "/api/v1/me/notifications", parentToken, null, null).expect(200)[0]["body"].asText() shouldBe "박하늘 has checked in"
    }

    @Test
    fun `권한 경계 - 담당 아닌 교사, 학부모, 타 기관`() {
        val owner = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "A학원", "ownerName" to "원장A", "email" to "a-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        val ownerToken = owner["accessToken"].asText()
        val instId = owner["user"]["memberships"][0]["institutionId"].asText()
        call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "비담당", "email" to "other-$run@ttok.dev", "temporaryPassword" to "Temp1234!")).expect(201)
        val otherTeacher = call(HttpMethod.POST, "/api/v1/auth/login", null, null,
            mapOf("loginId" to "other-$run@ttok.dev", "password" to "Temp1234!")).expect(200)["accessToken"].asText()

        val classId = call(HttpMethod.POST, "/api/v1/classes", ownerToken, instId, mapOf(
            "name" to "중등반", "capacity" to 5, "days" to listOf("MONDAY"), "startTime" to "18:00", "endTime" to "20:00",
        )).expect(201)["id"].asText()
        val studentId = call(HttpMethod.POST, "/api/v1/students", ownerToken, instId, mapOf(
            "name" to "정바다", "birthDate" to "2013-07-07", "classroomId" to classId,
            "guardians" to listOf(mapOf("phone" to parentPhone)),
        )).expect(201)["id"].asText()

        // 담당 반이 아닌 교사 → 403
        call(HttpMethod.POST, "/api/v1/attendance/check-in", otherTeacher, instId,
            mapOf("studentId" to studentId, "classroomId" to classId)).expect(403)
        // 교사는 직원 계정을 만들 수 없다
        call(HttpMethod.POST, "/api/v1/staff", otherTeacher, instId,
            mapOf("name" to "x", "email" to "x-$run@ttok.dev", "temporaryPassword" to "Temp1234!")).expect(403)

        // 다른 기관 원장은 A학원 데이터에 접근 불가
        val stranger = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "B학원", "ownerName" to "원장B", "email" to "b-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        call(HttpMethod.GET, "/api/v1/students", stranger["accessToken"].asText(), instId, null).expect(403)

        // 토큰 없이 → 401, 잘못된 비밀번호 → 401
        call(HttpMethod.GET, "/api/v1/students", null, instId, null).expect(401)
        call(HttpMethod.POST, "/api/v1/auth/login", null, null, mapOf("loginId" to "a-$run@ttok.dev", "password" to "wrong-pass1")).expect(401)

        // refresh 토큰으로 API 호출 불가, refresh 엔드포인트로는 재발급 가능
        val refresh = owner["refreshToken"].asText()
        call(HttpMethod.GET, "/api/v1/classes", refresh, instId, null).expect(401)
        call(HttpMethod.POST, "/api/v1/auth/refresh", null, null, mapOf("refreshToken" to refresh)).expect(200)["accessToken"].isTextual shouldBe true
    }

    @Test
    fun `커뮤니티 댓글·답글 푸시 - 받을 사람에게만, 내용은 싣지 않는다`() {
        val owner = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "C학원", "ownerName" to "원장C", "email" to "c-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        val ownerToken = owner["accessToken"].asText()
        val instId = owner["user"]["memberships"][0]["institutionId"].asText()
        call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "교사C", "email" to "tc-$run@ttok.dev", "temporaryPassword" to "Temp1234!", "role" to "TEACHER")).expect(201)
        val teacherToken = call(HttpMethod.POST, "/api/v1/auth/login", null, null,
            mapOf("loginId" to "tc-$run@ttok.dev", "password" to "Temp1234!")).expect(200)["accessToken"].asText()
        listOf(ownerToken to "fcm-owner-$run", teacherToken to "fcm-teacher-$run").forEach { (token, device) ->
            call(HttpMethod.PUT, "/api/v1/me/devices", token, null, mapOf("flavor" to "TEACHER", "platform" to "IOS", "token" to device)).expect(204)
            call(HttpMethod.POST, "/api/v1/community/rules", token, null, null).expect(200)
        }
        val postId = call(HttpMethod.POST, "/api/v1/community/boards/I-$instId-STAFF/posts", ownerToken, null,
            mapOf("category" to "FREE", "title" to "비밀 제목", "body" to "본문")).expect(201)["post"]["id"].asText()

        // 교사 댓글 → 글쓴이에게만
        val commentId = call(HttpMethod.POST, "/api/v1/community/posts/$postId/comments", teacherToken, null,
            mapOf("body" to "비밀 댓글")).expect(201)["comments"][0]["id"].asText()
        drainOutbox()
        push.sent shouldHaveSize 1
        push.sent[0].tokens shouldBe listOf("fcm-owner-$run")
        push.sent[0].title shouldBe "커뮤니티"
        push.sent[0].body shouldBe "내 글에 새 댓글이 달렸습니다"
        push.sent[0].data shouldBe mapOf("type" to "community", "postId" to postId)

        // 글쓴이 답글 → 댓글 쓴 사람에게만, 본인 글의 댓글 알림은 없다
        push.sent.clear()
        call(HttpMethod.POST, "/api/v1/community/posts/$postId/comments", ownerToken, null,
            mapOf("parentId" to commentId, "body" to "답글")).expect(201)
        drainOutbox()
        push.sent shouldHaveSize 1
        push.sent[0].tokens shouldBe listOf("fcm-teacher-$run")
        push.sent[0].body shouldBe "내 댓글에 새 답글이 달렸습니다"

        // 글쓴이가 푸시를 끄면 안 가고(새 댓글 수는 그대로 셈), 다시 켜면 간다
        push.sent.clear()
        val mePath = "/api/v1/community/me"
        call(HttpMethod.GET, mePath, ownerToken, null, null).expect(200)["pushEnabled"].asBoolean() shouldBe true
        call(HttpMethod.PUT, "$mePath/push", ownerToken, null, mapOf("enabled" to false)).expect(200)["pushEnabled"].asBoolean() shouldBe false
        call(HttpMethod.POST, "/api/v1/community/posts/$postId/comments", teacherToken, null, mapOf("body" to "두 번째 댓글")).expect(201)
        drainOutbox()
        push.sent shouldHaveSize 0
        call(HttpMethod.GET, mePath, ownerToken, null, null).expect(200)["newComments"].asInt() shouldBe 2
        call(HttpMethod.PUT, "$mePath/push", ownerToken, null, mapOf("enabled" to true)).expect(200)["rulesAgreed"].asBoolean() shouldBe true
        call(HttpMethod.POST, "/api/v1/community/posts/$postId/comments", teacherToken, null, mapOf("body" to "세 번째 댓글")).expect(201)
        drainOutbox()
        push.sent shouldHaveSize 1
    }

    @Test
    fun `교직원 공지 - 받는 사람마다 계정 언어로 나눠 보낸다`() {
        val owner = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "E학원", "ownerName" to "원장E", "email" to "e-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        val ownerToken = owner["accessToken"].asText()
        val instId = owner["user"]["memberships"][0]["institutionId"].asText()
        listOf("ko", "en").forEach { lang ->
            call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
                mapOf("name" to "교사$lang", "email" to "te-$lang-$run@ttok.dev", "temporaryPassword" to "Temp1234!", "role" to "TEACHER")).expect(201)
            val token = call(HttpMethod.POST, "/api/v1/auth/login", null, null,
                mapOf("loginId" to "te-$lang-$run@ttok.dev", "password" to "Temp1234!")).expect(200)["accessToken"].asText()
            call(HttpMethod.PUT, "/api/v1/me/locale", token, null, mapOf("locale" to lang)).expect(200)
            call(HttpMethod.PUT, "/api/v1/me/devices", token, null, mapOf("flavor" to "TEACHER", "platform" to "IOS", "token" to "fcm-e-$lang-$run")).expect(204)
        }
        call(HttpMethod.POST, "/api/v1/staff-memos", ownerToken, instId, mapOf("title" to "소방 점검")).expect(201)
        drainOutbox()
        push.sent.associate { it.tokens to (it.title to it.body) } shouldBe mapOf(
            listOf("fcm-e-ko-$run") to ("교직원 공지: 소방 점검" to "앱에서 확인해 주세요"),
            listOf("fcm-e-en-$run") to ("Staff memo: 소방 점검" to "Open the app to read it"),
        )
    }

    @Test
    fun `커뮤니티 신고를 처리하면 신고한 사람에게만 한 번 알리고, 내 신고에서 결과를 본다`() {
        val owner = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "D학원", "ownerName" to "원장D", "email" to "d-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        val ownerToken = owner["accessToken"].asText()
        val instId = owner["user"]["memberships"][0]["institutionId"].asText()
        call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "교사D", "email" to "td-$run@ttok.dev", "temporaryPassword" to "Temp1234!", "role" to "TEACHER")).expect(201)
        val teacherToken = call(HttpMethod.POST, "/api/v1/auth/login", null, null,
            mapOf("loginId" to "td-$run@ttok.dev", "password" to "Temp1234!")).expect(200)["accessToken"].asText()
        val admin = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "운영D", "ownerName" to "운영자", "email" to "opd-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        jdbc.update("insert into platform_admin (user_id) values (?)", UUID.fromString(admin["user"]["id"].asText()))
        val adminToken = admin["accessToken"].asText()
        listOf(ownerToken to "fcm-d-owner-$run", teacherToken to "fcm-d-teacher-$run").forEach { (token, device) ->
            call(HttpMethod.PUT, "/api/v1/me/devices", token, null, mapOf("flavor" to "TEACHER", "platform" to "IOS", "token" to device)).expect(204)
            call(HttpMethod.POST, "/api/v1/community/rules", token, null, null).expect(200)
        }
        fun write(title: String) = call(HttpMethod.POST, "/api/v1/community/boards/I-$instId-STAFF/posts", ownerToken, null,
            mapOf("category" to "FREE", "title" to title, "body" to "본문")).expect(201)["post"]["id"].asText()
        fun resolve(postId: String, action: String) =
            call(HttpMethod.POST, "/api/v1/platform/community/POST/$postId/resolve", adminToken, null, mapOf("action" to action)).expect(204)
        fun myReports() = call(HttpMethod.GET, "/api/v1/community/me/reports", teacherToken, null, null).expect(200)

        val bad = write("숨길 글")
        val fine = write("괜찮은 글")
        listOf(bad, fine).forEach {
            call(HttpMethod.POST, "/api/v1/community/posts/$it/report", teacherToken, null, mapOf("reason" to "ABUSE")).expect(204)
        }
        myReports().map { it["outcome"].asText() } shouldBe listOf("REVIEWING", "REVIEWING")
        call(HttpMethod.GET, "/api/v1/community/me/reports", ownerToken, null, null).expect(200) shouldHaveSizeOf 0

        push.sent.clear()
        resolve(bad, "HIDE")
        drainOutbox()
        push.sent shouldHaveSize 1
        push.sent[0].tokens shouldBe listOf("fcm-d-teacher-$run")
        push.sent[0].body shouldBe "신고하신 내용의 검토가 끝났습니다"
        push.sent[0].data shouldBe mapOf("type" to "community", "view" to "reports")

        // 이미 처리한 신고는 다시 알리지 않는다
        resolve(bad, "HIDE")
        drainOutbox()
        push.sent shouldHaveSize 1

        // 푸시를 끄면 알림은 안 가지만 결과는 볼 수 있다
        call(HttpMethod.PUT, "/api/v1/community/me/push", teacherToken, null, mapOf("enabled" to false)).expect(200)
        resolve(fine, "DISMISS")
        drainOutbox()
        push.sent shouldHaveSize 1

        val byOutcome = myReports().associateBy { it["outcome"].asText() }
        byOutcome.keys shouldBe setOf("ACTIONED", "KEPT")
        byOutcome.getValue("ACTIONED")["postTitle"].isNull shouldBe true
        byOutcome.getValue("KEPT")["postId"].asText() shouldBe fine
        byOutcome.getValue("KEPT")["postTitle"].asText() shouldBe "괜찮은 글"
    }

    @Test
    fun `자동 숨김된 글을 문제 없음으로 닫으면 다시 보이고, 처리된 신고는 다시 세지 않는다`() {
        val owner = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "F학원", "ownerName" to "원장F", "email" to "f-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        val ownerToken = owner["accessToken"].asText()
        val instId = owner["user"]["memberships"][0]["institutionId"].asText()
        val admin = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "운영F", "ownerName" to "운영자", "email" to "opf-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        jdbc.update("insert into platform_admin (user_id) values (?)", UUID.fromString(admin["user"]["id"].asText()))
        val teachers = listOf(1, 2).map { n ->
            call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
                mapOf("name" to "교사F$n", "email" to "tf$n-$run@ttok.dev", "temporaryPassword" to "Temp1234!", "role" to "TEACHER")).expect(201)
            call(HttpMethod.POST, "/api/v1/auth/login", null, null,
                mapOf("loginId" to "tf$n-$run@ttok.dev", "password" to "Temp1234!")).expect(200)["accessToken"].asText()
        }
        (teachers + ownerToken).forEach { call(HttpMethod.POST, "/api/v1/community/rules", it, null, null).expect(200) }
        val postId = call(HttpMethod.POST, "/api/v1/community/boards/I-$instId-STAFF/posts", ownerToken, null,
            mapOf("category" to "FREE", "title" to "신고된 글", "body" to "본문")).expect(201)["post"]["id"].asText()
        val path = "/api/v1/community/posts/$postId"
        // 기관 게시판은 3명이 신고하면 자동 숨김 — 앞의 두 명은 바로 넣는다
        listOf(owner, admin).forEach {
            jdbc.update(
                "insert into community_report (id, target_type, target_id, reporter_id, reason, created_at) values (?, 'POST', ?, ?, 'ABUSE', now())",
                UUID.randomUUID(), UUID.fromString(postId), UUID.fromString(it["user"]["id"].asText()),
            )
        }
        call(HttpMethod.POST, "$path/report", teachers[0], null, mapOf("reason" to "ABUSE")).expect(204)
        call(HttpMethod.GET, path, teachers[1], null, null).expect(404)

        call(HttpMethod.POST, "/api/v1/platform/community/POST/$postId/resolve", admin["accessToken"].asText(), null, mapOf("action" to "DISMISS")).expect(204)
        call(HttpMethod.GET, path, teachers[1], null, null).expect(200)

        call(HttpMethod.POST, "$path/report", teachers[1], null, mapOf("reason" to "ABUSE")).expect(204)
        call(HttpMethod.GET, path, teachers[0], null, null).expect(200)
    }

    // ── helpers ──
    private fun drainOutbox() { while (processOutbox.processBatch(50) > 0) Unit }

    private data class Res(val status: Int, val body: JsonNode)

    private fun Res.expect(code: Int): JsonNode {
        if (status != code) throw AssertionError("expected HTTP $code but was $status: $body")
        return body
    }

    private infix fun JsonNode.shouldHaveSizeOf(n: Int) = size() shouldBe n

    private fun call(method: HttpMethod, path: String, token: String?, instId: String?, body: Any?, idempotencyKey: String? = null): Res {
        val req = request(method, path).contentType(MediaType.APPLICATION_JSON)
        token?.let { req.header("Authorization", "Bearer $it") }
        instId?.let { req.header("X-Institution-Id", it) }
        idempotencyKey?.let { req.header("Idempotency-Key", it) }
        body?.let { req.content(json.writeValueAsString(it)) }
        val res = mvc.perform(req).andReturn().response
        val text = res.getContentAsString(Charsets.UTF_8)
        return Res(res.status, if (text.isBlank()) json.nullNode() else json.readTree(text))
    }
}
