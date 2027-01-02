package com.ttokttok.api

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ttokttok.adapter.out.notification.RecordingAlimtalkSender
import com.ttokttok.adapter.out.notification.RecordingEmailSender
import com.ttokttok.application.port.`in`.ProcessOutboxUseCase
import com.ttokttok.application.port.out.SendAlimtalkPort
import com.ttokttok.application.port.out.SendEmailPort
import com.ttokttok.application.port.out.SpreadsheetPort
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import java.util.UUID

/**
 * S3–4 원생·교직원 관리 인수 테스트:
 * 목록 검색(STU-001) · 엑셀 업로드(STU-002) · 초대→가입승인(STU-004/005) · 반 이동/퇴원(STU-006/012)
 * · 반 삭제 규칙(CLS-002) · 교직원 목록(STF-001) · 임시 비밀번호(AUTH-004/005)
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StudentManagementIntegrationTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var processOutbox: ProcessOutboxUseCase
    @Autowired lateinit var alimtalkPort: SendAlimtalkPort
    @Autowired lateinit var emailPort: SendEmailPort
    @Autowired lateinit var sheets: SpreadsheetPort
    @Autowired lateinit var jdbc: JdbcTemplate

    private val alimtalk get() = alimtalkPort as RecordingAlimtalkSender
    private val email get() = emailPort as RecordingEmailSender
    private val run = UUID.randomUUID().toString().take(8)
    private fun phone() = "010" + (10_000_000 + (Math.random() * 89_999_999).toInt())

    private lateinit var ownerToken: String
    private lateinit var instId: String
    private lateinit var classA: String
    private lateinit var classB: String

    @BeforeEach
    fun setUp() {
        drainOutbox()
        alimtalk.sent.clear()
        email.sent.clear()
        val owner = call(HttpMethod.POST, "/api/v1/auth/institutions", null, null,
            mapOf("institutionName" to "똑똑영어", "ownerName" to "한원장", "email" to "owner-$run@ttok.dev", "password" to "Passw0rd!")).expect(201)
        ownerToken = owner["accessToken"].asText()
        instId = owner["user"]["memberships"][0]["institutionId"].asText()
        classA = newClass("초등 A반", 10)
        classB = newClass("초등 B반", 10)
    }

    @Test
    fun `원생 검색 - 이름·보호자 번호 뒷 4자리·상태 필터·페이징`() {
        val p = phone()
        newStudent("김하나", classA, p)
        newStudent("이두리", classA, phone())
        newStudent("박세나", classB, phone())

        search("keyword=하나")["totalElements"].asLong() shouldBe 1
        search("keyword=${p.takeLast(4)}")["items"][0]["name"].asText() shouldBe "김하나"
        search("classId=$classA")["totalElements"].asLong() shouldBe 2
        val paged = search("size=2&page=0")
        paged["items"].size() shouldBe 2
        paged["totalPages"].asInt() shouldBe 2
        search("status=WITHDRAWN")["totalElements"].asLong() shouldBe 0
    }

    @Test
    fun `이름순 목록은 글자 수와 상관없이 가나다순이다`() {
        listOf("하늘", "가나다라", "박세나", "남궁민수", "나리").forEach { newStudent(it, classA, phone()) }
        search("size=10")["items"].map { it["name"].asText() } shouldBe listOf("가나다라", "나리", "남궁민수", "박세나", "하늘")
    }

    @Test
    fun `반 이동 이력과 퇴원 처리, 빈 반만 삭제`() {
        val id = newStudent("정다운", classA, phone())["id"].asText()

        // 소속 학생이 있으면 반 삭제 불가
        call(HttpMethod.DELETE, "/api/v1/classes/$classA", ownerToken, instId, null).expect(409)["code"].asText() shouldBe "CLASS_NOT_EMPTY"

        call(HttpMethod.POST, "/api/v1/students/$id/class-move", ownerToken, instId, mapOf("toClassroomId" to classB))
            .expect(200)["classroomIds"][0].asText() shouldBe classB
        val detail = call(HttpMethod.GET, "/api/v1/students/$id", ownerToken, instId, null).expect(200)
        detail["classHistory"].size() shouldBe 2
        detail["classHistory"].any { it["classroomId"].asText() == classA && !it["toDate"].isNull } shouldBe true

        // A반은 이제 비었으므로 삭제 가능
        call(HttpMethod.DELETE, "/api/v1/classes/$classA", ownerToken, instId, null).expect(204)

        // 퇴원: 사유 필수 → 이력 기록 + 반 소속 마감
        call(HttpMethod.POST, "/api/v1/students/$id/status", ownerToken, instId, mapOf("status" to "WITHDRAWN")).expect(400)
        call(HttpMethod.POST, "/api/v1/students/$id/status", ownerToken, instId,
            mapOf("status" to "WITHDRAWN", "reason" to "MOVING", "note" to "이사")).expect(200)["classroomIds"].size() shouldBe 0
        val after = call(HttpMethod.GET, "/api/v1/students/$id", ownerToken, instId, null).expect(200)
        after["statusHistory"][0]["reason"].asText() shouldBe "MOVING"
        search("status=WITHDRAWN")["totalElements"].asLong() shouldBe 1
    }

    @Test
    fun `초대 링크 → 학부모 제출 → 승인으로 원생 생성`() {
        val p = phone()
        call(HttpMethod.POST, "/api/v1/invitations/parents", ownerToken, instId, mapOf("phone" to p)).expect(201)
        drainOutbox()
        val invite = alimtalk.sent.single { it.templateCode == "TTOK_JOIN_INVITE" }
        invite.phone.digits shouldBe p
        val joinUrl = invite.variables.getValue("joinUrl")
        joinUrl shouldStartWith "https://ttok.app/join/"
        val token = joinUrl.substringAfterLast("/")

        // 로그인 없이 링크 열람·제출
        call(HttpMethod.GET, "/api/v1/join/$token", null, null, null).expect(200)["institutionName"].asText() shouldBe "똑똑영어"
        call(HttpMethod.POST, "/api/v1/join/$token", null, null,
            mapOf("childName" to "최아라", "birthDate" to "2016-05-05", "guardianName" to "최아빠", "relation" to "부")).expect(201)
        call(HttpMethod.GET, "/api/v1/join/invalid-token-xxxxxxxx", null, null, null).expect(404)

        val pending = call(HttpMethod.GET, "/api/v1/join-requests?status=PENDING", ownerToken, instId, null).expect(200)
        pending.size() shouldBe 1
        val reqId = pending[0]["id"].asText()

        val student = call(HttpMethod.POST, "/api/v1/join-requests/$reqId/approve", ownerToken, instId, mapOf("classroomId" to classA)).expect(200)
        student["name"].asText() shouldBe "최아라"
        student["classroomIds"][0].asText() shouldBe classA
        // 두 번 승인 불가
        call(HttpMethod.POST, "/api/v1/join-requests/$reqId/approve", ownerToken, instId, mapOf("classroomId" to classA)).expect(409)

        drainOutbox()
        alimtalk.sent.any { it.templateCode == "TTOK_JOIN_APPROVED" && it.variables["classroomName"] == "초등 A반" } shouldBe true
    }

    @Test
    fun `엑셀 업로드 - 오류 행만 걸러내고 정상 행만 확정`() {
        call(HttpMethod.GET, "/api/v1/students/import/template", ownerToken, instId, null, raw = true).status shouldBe 200

        val dupPhone = phone()
        val file = sheets.write(
            "원생등록", listOf("이름*", "생년월일*", "반명*", "보호자 연락처*", "보호자 관계", "학년", "메모"),
            listOf(
                listOf("엑셀일", "2017-01-01", "초등 A반", dupPhone, "모", "초3", ""),
                listOf("엑셀이", "2017-02-30", "초등 A반", phone(), "", "", ""),          // 잘못된 날짜
                listOf("엑셀삼", "2017-03-03", "없는반", phone(), "", "", ""),            // 미등록 반
                listOf("엑셀사", "2017-04-04", "초등 B반", "02-123-4567", "", "", ""),     // 연락처 형식
                listOf("엑셀일", "2017-01-01", "초등 A반", dupPhone, "모", "", ""),        // 파일 내 중복
                listOf("엑셀오", "2017-05-05", "초등 B반", phone(), "부", "초2", "형제 있음"),
            ),
        )
        val res = mvc.perform(
            multipart("/api/v1/students/import").file(MockMultipartFile("file", "students.xlsx", "application/octet-stream", file))
                .header("Authorization", "Bearer $ownerToken").header("X-Institution-Id", instId),
        ).andReturn().response
        res.status shouldBe 200
        val validated = json.readTree(res.contentAsString)
        validated["totalRows"].asInt() shouldBe 6
        validated["validRows"].asInt() shouldBe 2
        validated["errors"].map { it["rowNumber"].asInt() }.toSet() shouldBe setOf(3, 4, 5, 6)
        val jobId = validated["jobId"].asText()

        call(HttpMethod.GET, "/api/v1/students/import/$jobId/errors", ownerToken, instId, null, raw = true).status shouldBe 200
        call(HttpMethod.POST, "/api/v1/students/import/$jobId/commit", ownerToken, instId, mapOf("sendInstallGuide" to true))
            .expect(200)["created"].asInt() shouldBe 2
        call(HttpMethod.POST, "/api/v1/students/import/$jobId/commit", ownerToken, instId, null).expect(409)

        search("keyword=엑셀")["totalElements"].asLong() shouldBe 2
        drainOutbox()
        alimtalk.sent.count { it.templateCode == "TTOK_APP_INSTALL" } shouldBe 2
    }

    @Test
    fun `엑셀 업로드 영어 - 영어 템플릿을 그대로 올릴 수 있고 행 오류도 영어다`() {
        fun english(path: String) = mvc.perform(
            request(HttpMethod.GET, path).header("Authorization", "Bearer $ownerToken").header("X-Institution-Id", instId).header("Accept-Language", "en"),
        ).andReturn().response.also { it.status shouldBe 200 }.contentAsByteArray

        val headers = sheets.read(english("/api/v1/students/import/template"), 10).first().cells.keys.toList()
        headers.toSet() shouldBe setOf("Name*", "Birth date*", "Class name*", "Guardian phone*", "Guardian relation", "Grade", "Memo")

        val columns = listOf("Name*", "Birth date*", "Class name*", "Guardian phone*", "Guardian relation", "Grade", "Memo")
        val file = sheets.write("Students", columns, listOf(
            listOf("Amy Lee", "2017-01-01", "초등 A반", phone(), "Mother", "", ""),
            listOf("Ben Lee", "2017-03-03", "없는반", phone(), "", "", ""),
        ))
        val res = mvc.perform(
            multipart("/api/v1/students/import").file(MockMultipartFile("file", "students.xlsx", "application/octet-stream", file))
                .header("Authorization", "Bearer $ownerToken").header("X-Institution-Id", instId).header("Accept-Language", "en"),
        ).andReturn().response
        res.status shouldBe 200
        val validated = json.readTree(res.getContentAsString(Charsets.UTF_8))
        validated["validRows"].asInt() shouldBe 1
        validated["errors"].size() shouldBe 1
        validated["errors"][0]["column"].asText() shouldBe "Class name*"
        validated["errors"][0]["message"].asText() shouldBe "Class not registered: 없는반"

        val row = sheets.read(english("/api/v1/students/import/${validated["jobId"].asText()}/errors"), 10).single().cells
        row shouldBe mapOf("Row" to "3", "Column" to "Class name*", "Error" to "Class not registered: 없는반")
    }

    @Test
    fun `같은 Idempotency-Key 로 다시 보낸 알림장·행사는 한 번만 만든다`() {
        newStudent("김하나", classA, phone())
        val targets = listOf(mapOf("scope" to "CLASS", "id" to classA))
        val startsAt = java.time.Instant.now().plus(java.time.Duration.ofDays(3)).toString()
        val bodies = mapOf(
            "notices" to mapOf("title" to "안내", "body" to "내일 체험학습", "targets" to targets),
            "events" to mapOf("title" to "소풍", "startsAt" to startsAt, "rsvpEnabled" to false, "targets" to targets),
        )
        bodies.forEach { (path, body) ->
            fun send(key: String?) = call(HttpMethod.POST, "/api/v1/$path", ownerToken, instId, body, idempotencyKey = key).expect(201)["id"].asText()
            val first = send("$run-1")
            send("$run-1") shouldBe first
            (send("$run-2") != first) shouldBe true
            // 키가 없으면(관리자 웹) 보낼 때마다 만든다
            (send(null) != first) shouldBe true
            call(HttpMethod.GET, "/api/v1/$path", ownerToken, instId, null).expect(200)["totalElements"].asLong() shouldBe 3
        }

        // 실패한 요청의 키는 남지 않아 고쳐서 다시 보낼 수 있다
        val empty = mapOf("title" to "안내", "body" to "본문", "targets" to listOf(mapOf("scope" to "CLASS", "id" to classB)))
        call(HttpMethod.POST, "/api/v1/notices", ownerToken, instId, empty, idempotencyKey = "$run-3").expect(400)["code"].asText() shouldBe "NO_RECIPIENTS"
        call(HttpMethod.POST, "/api/v1/notices", ownerToken, instId, bodies.getValue("notices"), idempotencyKey = "$run-3").expect(201)
    }

    @Test
    fun `앨범 - 올리고 다시 보내도 하나, 목록·상세·삭제`() {
        // 서명 URL 만 만들고 S3 에는 접속하지 않는다
        System.setProperty("aws.accessKeyId", "test")
        System.setProperty("aws.secretAccessKey", "test")
        newStudent("김하나", classA, phone())
        val file = UUID.randomUUID()
        jdbc.update(
            """insert into stored_file (id, institution_id, uploader_id, purpose, original_name, mime, size, storage_key, status)
               select ?, m.institution_id, m.user_id, 'ALBUM_MEDIA', 'a.mp4', 'video/mp4', 10, ?, 'UPLOADED' from membership m where m.institution_id = ?""",
            file, "test/$file.mp4", UUID.fromString(instId),
        ) shouldBe 1
        val body = mapOf("title" to "소풍", "files" to listOf(file), "targets" to listOf(mapOf("scope" to "CLASS", "id" to classA)))
        val id = call(HttpMethod.POST, "/api/v1/albums", ownerToken, instId, body, idempotencyKey = "$run-a").expect(201)["id"].asText()
        call(HttpMethod.POST, "/api/v1/albums", ownerToken, instId, body, idempotencyKey = "$run-a").expect(201)["id"].asText() shouldBe id

        val row = call(HttpMethod.GET, "/api/v1/albums", ownerToken, instId, null).expect(200).single()
        row["itemCount"].asInt() shouldBe 1
        row["recipients"].asInt() shouldBe 1
        call(HttpMethod.GET, "/api/v1/albums/$id", ownerToken, instId, null).expect(200)["items"][0]["mime"].asText() shouldBe "video/mp4"

        call(HttpMethod.DELETE, "/api/v1/albums/$id", ownerToken, instId, null).expect(204)
        call(HttpMethod.GET, "/api/v1/albums", ownerToken, instId, null).expect(200).size() shouldBe 0
    }

    @Test
    fun `교재와 진도 - 쓰고 고치고 알림장에 인용하고 지운다`() {
        val book = call(HttpMethod.POST, "/api/v1/classes/$classA/textbooks", ownerToken, instId, mapOf("name" to "수학 3-1")).expect(201)["id"].asText()
        call(HttpMethod.GET, "/api/v1/classes/$classA/textbooks", ownerToken, instId, null).expect(200)[0]["name"].asText() shouldBe "수학 3-1"
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"))

        val path = "/api/v1/classes/$classA/progress"
        // 다른 반의 교재는 쓸 수 없다
        call(HttpMethod.POST, "/api/v1/classes/$classB/progress", ownerToken, instId,
            mapOf("date" to "$today", "textbookId" to book, "content" to "1단원")).expect(400)["code"].asText() shouldBe "INVALID_TEXTBOOK"
        val id = call(HttpMethod.POST, path, ownerToken, instId,
            mapOf("date" to "$today", "textbookId" to book, "content" to "1단원", "homework" to null)).expect(201)["id"].asText()
        // 교재 없이도 고칠 수 있다
        call(HttpMethod.PUT, "/api/v1/progress/$id", ownerToken, instId,
            mapOf("date" to "$today", "textbookId" to null, "content" to "2단원", "homework" to "p.10")).expect(200)
        val row = call(HttpMethod.GET, "$path?from=${today.minusDays(90)}", ownerToken, instId, null).expect(200).single()
        row["content"].asText() shouldBe "2단원"
        row["textbookId"].isNull shouldBe true
        row["authorName"].asText() shouldBe "한원장"

        call(HttpMethod.POST, "/api/v1/curriculum/quote", ownerToken, instId, mapOf("classroomIds" to listOf(classA, classB)))
            .expect(200)["text"].asText() shouldBe "[초등 A반] ${today.monthValue}/${today.dayOfMonth} 진도: 2단원\n숙제: p.10"

        call(HttpMethod.DELETE, "/api/v1/progress/$id", ownerToken, instId, null).expect(204)
        call(HttpMethod.GET, path, ownerToken, instId, null).expect(200).size() shouldBe 0
    }

    @Test
    fun `교직원이 먼저 말 걸기 - 연결된 보호자만, 교사는 담당 반만, 보내기 전에는 학부모 목록에 없다`() {
        val p = phone()
        val mine = newStudent("김하나", classA, p)["id"].asText()
        val other = newStudent("박세나", classB, phone())["id"].asText()
        val teacher = call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "유선생", "email" to "t-$run@ttok.dev", "temporaryPassword" to "Temp1234!")).expect(201)["userId"].asText()
        call(HttpMethod.PUT, "/api/v1/classes/$classA/teachers", ownerToken, instId, mapOf("teacherIds" to listOf(teacher))).expect(200)
        val teacherToken = login("t-$run@ttok.dev", "Temp1234!")["accessToken"].asText()
        fun open(token: String, student: String) = call(HttpMethod.POST, "/api/v1/conversations/open", token, instId, mapOf("studentId" to student))

        open(teacherToken, mine).expect(400)["code"].asText() shouldBe "NO_LINKED_GUARDIAN"

        val parentToken = call(HttpMethod.POST, "/api/v1/auth/parents", null, null,
            mapOf("name" to "김엄마", "phone" to p, "password" to "Parent123")).expect(201)["accessToken"].asText()
        val conv = open(teacherToken, mine).expect(200).single()
        conv["guardian"]["name"].asText() shouldBe "김엄마"
        val id = conv["id"].asText()
        // 다시 열어도 같은 대화
        open(ownerToken, mine).expect(200).single()["id"].asText() shouldBe id

        fun parentList() = call(HttpMethod.GET, "/api/v1/me/conversations", parentToken, null, null).expect(200)
        parentList().size() shouldBe 0
        call(HttpMethod.POST, "/api/v1/conversations/$id/messages", teacherToken, instId, mapOf("body" to "안녕하세요")).expect(201)["side"].asText() shouldBe "STAFF"
        parentList().single()["unread"].asInt() shouldBe 1

        // 담당 반이 아닌 원생은 교사가 열 수 없다
        val q = phone()
        val third = newStudent("최다른", classB, q)["id"].asText()
        call(HttpMethod.POST, "/api/v1/auth/parents", null, null, mapOf("name" to "최아빠", "phone" to q, "password" to "Parent123")).expect(201)
        open(teacherToken, third).expect(403)
        open(ownerToken, other).expect(400)["code"].asText() shouldBe "NO_LINKED_GUARDIAN"
    }

    @Test
    fun `상담 시간 열기 - 겹치는 시간은 빼고, 예약된 상담은 지우지 못하고 취소만 한다`() {
        val p = phone()
        val student = newStudent("김하나", classA, p)["id"].asText()
        val teacher = call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "유선생", "email" to "t-$run@ttok.dev", "temporaryPassword" to "Temp1234!")).expect(201)["userId"].asText()
        call(HttpMethod.PUT, "/api/v1/classes/$classA/teachers", ownerToken, instId, mapOf("teacherIds" to listOf(teacher))).expect(200)
        val teacherToken = login("t-$run@ttok.dev", "Temp1234!")["accessToken"].asText()
        val parentToken = call(HttpMethod.POST, "/api/v1/auth/parents", null, null,
            mapOf("name" to "김엄마", "phone" to p, "password" to "Parent123")).expect(201)["accessToken"].asText()
        val date = java.time.LocalDate.now().plusDays(3).toString()
        fun open(token: String, start: String, minutes: Int, count: Int, rest: Int) = call(HttpMethod.POST, "/api/v1/consult-slots", token, instId,
            mapOf("date" to date, "startTime" to start, "minutes" to minutes, "count" to count, "breakMinutes" to rest))

        // 16:00~16:20, 16:30~16:50
        val first = open(teacherToken, "16:00", 20, 2, 10).expect(201)
        first.size() shouldBe 2
        open(teacherToken, "16:10", 20, 1, 0).expect(409)["code"].asText() shouldBe "ALREADY_OPEN"
        // 16:20~16:30 은 맞닿기만 해서 열리고 16:30~16:40 은 겹쳐서 빠진다
        open(teacherToken, "16:20", 10, 2, 0).expect(201).size() shouldBe 1
        // 다른 선생님의 시간과는 겹쳐도 된다
        open(ownerToken, "16:10", 20, 1, 0).expect(201).size() shouldBe 1

        call(HttpMethod.GET, "/api/v1/me/consult-slots", parentToken, null, null).expect(200).size() shouldBe 4
        val id = first[0]["id"].asText()
        call(HttpMethod.POST, "/api/v1/me/consult-slots/$id/book", parentToken, null, mapOf("studentId" to student)).expect(200)["status"].asText() shouldBe "BOOKED"
        call(HttpMethod.DELETE, "/api/v1/consult-slots/$id", teacherToken, instId, null).expect(409)["code"].asText() shouldBe "HAS_BOOKING"
        call(HttpMethod.POST, "/api/v1/consult-slots/$id/cancel", teacherToken, instId, mapOf("reason" to "출장")).expect(200)["cancelReason"].asText() shouldBe "출장"

        // 취소한 시간은 다시 열 수 있고, 예약이 없으면 지울 수 있다
        val again = open(teacherToken, "16:00", 20, 1, 0).expect(201).single()["id"].asText()
        call(HttpMethod.DELETE, "/api/v1/consult-slots/$again", teacherToken, instId, null).expect(204)
    }

    @Test
    fun `알림장 템플릿 - 많이 쓴 순, 공지 양식은 원장·실장만, 고치고 지우기는 만든 사람과 원장·실장만`() {
        call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "유선생", "email" to "t-$run@ttok.dev", "temporaryPassword" to "Temp1234!")).expect(201)
        val teacherToken = login("t-$run@ttok.dev", "Temp1234!")["accessToken"].asText()
        fun template(name: String, kind: String = "NOTE") = mapOf("kind" to kind, "name" to name, "title" to "$name 제목", "body" to "$name 본문")
        fun create(token: String, body: Any) = call(HttpMethod.POST, "/api/v1/notice-templates", token, instId, body)
        fun names(kind: String) = call(HttpMethod.GET, "/api/v1/notice-templates?kind=$kind", teacherToken, instId, null).expect(200).map { it["name"].asText() }

        val owners = create(ownerToken, template("가정통신")).expect(201)["id"].asText()
        val mine = create(teacherToken, template("준비물")).expect(201)["id"].asText()
        create(teacherToken, template("휴원", "ANNOUNCEMENT")).expect(403)
        create(ownerToken, template("휴원", "ANNOUNCEMENT")).expect(201)
        create(teacherToken, template(" ")).expect(400)

        names("NOTE") shouldBe listOf("가정통신", "준비물")
        call(HttpMethod.POST, "/api/v1/notice-templates/$mine/use", teacherToken, instId, null).expect(204)
        names("NOTE") shouldBe listOf("준비물", "가정통신")
        names("ANNOUNCEMENT") shouldBe listOf("휴원")

        call(HttpMethod.PUT, "/api/v1/notice-templates/$owners", teacherToken, instId, template("바꿈")).expect(403)
        call(HttpMethod.DELETE, "/api/v1/notice-templates/$owners", teacherToken, instId, null).expect(403)
        call(HttpMethod.DELETE, "/api/v1/notice-templates/$mine", teacherToken, instId, null).expect(204)
        call(HttpMethod.DELETE, "/api/v1/notice-templates/$owners", ownerToken, instId, null).expect(204)
        names("NOTE") shouldBe emptyList()
    }

    @Test
    fun `교직원 목록과 임시 비밀번호 → 변경`() {
        val teacher = call(HttpMethod.POST, "/api/v1/staff", ownerToken, instId,
            mapOf("name" to "유선생", "email" to "t-$run@ttok.dev", "temporaryPassword" to "Temp1234!")).expect(201)["userId"].asText()
        call(HttpMethod.PUT, "/api/v1/classes/$classA/teachers", ownerToken, instId, mapOf("teacherIds" to listOf(teacher))).expect(200)

        val staff = call(HttpMethod.GET, "/api/v1/staff", ownerToken, instId, null).expect(200)
        staff.size() shouldBe 2
        staff.single { it["userId"].asText() == teacher }["classrooms"][0]["name"].asText() shouldBe "초등 A반"
        // 교사는 담당 반 목록에서 인원·교사명을 함께 본다
        val teacherToken = login("t-$run@ttok.dev", "Temp1234!")["accessToken"].asText()
        val myClasses = call(HttpMethod.GET, "/api/v1/classes", teacherToken, instId, null).expect(200)
        myClasses.size() shouldBe 1
        myClasses[0]["teacherNames"][0].asText() shouldBe "유선생"

        // 미가입 이메일도 202 (존재 여부 비노출), 메일은 가입자에게만
        call(HttpMethod.POST, "/api/v1/auth/password/temp", null, null, mapOf("email" to "nobody-$run@ttok.dev")).expect(202)
        call(HttpMethod.POST, "/api/v1/auth/password/temp", null, null, mapOf("email" to "t-$run@ttok.dev")).expect(202)
        val mail = email.sent.single()
        val temp = Regex("임시 비밀번호는 (\\S+) 입니다").find(mail.body)!!.groupValues[1]

        login("t-$run@ttok.dev", "Temp1234!", expect = 401)
        val tempLogin = login("t-$run@ttok.dev", temp)
        tempLogin["user"]["mustChangePassword"].asBoolean() shouldBe true
        call(HttpMethod.PUT, "/api/v1/auth/password", tempLogin["accessToken"].asText(), null,
            mapOf("currentPassword" to temp, "newPassword" to "NewPass99")).expect(204)
        login("t-$run@ttok.dev", "NewPass99")["user"]["mustChangePassword"].asBoolean() shouldBe false
    }

    // ── helpers ──
    private fun newClass(name: String, capacity: Int) = call(HttpMethod.POST, "/api/v1/classes", ownerToken, instId, mapOf(
        "name" to name, "capacity" to capacity, "days" to listOf("MONDAY", "WEDNESDAY"), "startTime" to "15:00", "endTime" to "17:00",
    )).expect(201)["id"].asText()

    private fun newStudent(name: String, classId: String, phone: String) = call(HttpMethod.POST, "/api/v1/students", ownerToken, instId, mapOf(
        "name" to name, "birthDate" to "2017-03-02", "classroomId" to classId, "guardians" to listOf(mapOf("phone" to phone)),
    )).expect(201)

    private fun search(query: String) = call(HttpMethod.GET, "/api/v1/students?$query", ownerToken, instId, null).expect(200)

    private fun login(id: String, pw: String, expect: Int = 200) =
        call(HttpMethod.POST, "/api/v1/auth/login", null, null, mapOf("loginId" to id, "password" to pw)).expect(expect)

    private fun drainOutbox() { while (processOutbox.processBatch(50) > 0) Unit }

    private data class Res(val status: Int, val body: JsonNode)

    private fun Res.expect(code: Int): JsonNode {
        if (status != code) throw AssertionError("expected HTTP $code but was $status: $body")
        return body
    }

    private fun call(method: HttpMethod, path: String, token: String?, instId: String?, body: Any?, raw: Boolean = false, idempotencyKey: String? = null): Res {
        val req = request(method, path).contentType(MediaType.APPLICATION_JSON)
        token?.let { req.header("Authorization", "Bearer $it") }
        instId?.let { req.header("X-Institution-Id", it) }
        idempotencyKey?.let { req.header("Idempotency-Key", it) }
        body?.let { req.content(json.writeValueAsString(it)) }
        val res = mvc.perform(req).andReturn().response
        if (raw) return Res(res.status, json.nullNode())
        val text = res.getContentAsString(Charsets.UTF_8)
        return Res(res.status, if (text.isBlank()) json.nullNode() else json.readTree(text))
    }
}
