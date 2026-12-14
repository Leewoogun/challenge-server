package com.lwg.challenge.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lwg.challenge.core.auth.JwtTokenProvider
import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.auth.KakaoUnlinkPort
import com.lwg.challenge.domain.common.ResponseCode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.condition.EnabledIf
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * e2e-harness 2단계 — **포인트 부족 전 생애** 실DB 시나리오 (S1~S11).
 *
 * 실제 Postgres(Testcontainers) + Flyway V1~V18 + 전체 Spring 컨텍스트. 상태는 **API 로만** 만든다:
 * MockMvc(SecurityFilter → 컨트롤러 → 서비스 프록시 → JPA → DB) 와, 동시성(S2·S6)은 실제 Tomcat 포트로의 병렬 HTTP.
 *
 * API 가 아닌 것은 스펙이 허용한 세 가지뿐이다:
 *  (a) 준비 — 사용자·친구 행 삽입, 잔액 세팅(지급 행 역산 — `scripts/play.sh cmd_balance` 와 같은 방식, points = Σ원장 유지)
 *  (b) 마감 넘기기 — `challenge_date`/`deadline` UPDATE(`play.sh judge` 와 같은 방식) 후 판정은 개발용 `POST /api/v1/dev/judge`
 *      (= 자정 배치의 `ChallengeJudgementRunner.run()`)
 *  (c) 탈퇴는 실제 `DELETE /api/v1/users/me` — 카카오 unlink 포트만 [MockitoBean] 으로 대체
 *
 * 인증은 실제 `POST /challenges/{id}/verification`(JPEG multipart) 로 올린다. AI 판별은 키를 비워 NoOp(통과).
 *
 * 매 시나리오 끝([AfterEach])에 불변식 I1~I3 을, 실패한 요청마다 [unchanged] 로 I4 를 단언한다.
 * ⚠️ point-ledger(L4·L5·L13·L17) 구현 시 S7·S9·S10 의 기대값이 바뀐다 — 해당 줄에 `// point-ledger 에서 개정`.
 *
 * 🔴 notification-landing N7 §2 이후 **생성 시점에 잔액이 부족한 초대자에게는 도전장을 걸 수 없다**(700). 그래서
 * "받는 사람이 부족한 상태에서 수락(705)" 을 보는 S3·S4·S7 은 **생성 때는 충분 → 생성 뒤 잔액을 낮춤 → 수락 705** 로
 * 준비한다(계약 §0 — 생성 뒤 줄어든 경우는 기존 705 가 받는다). 잔액을 낮추는 것은 (a) 준비 방식과 같다([setBalance]).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.MethodName::class)
@EnabledIf(
    value = "com.lwg.challenge.integration.PointLifecycleE2ETest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class PointLifecycleE2ETest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider
    @Autowired lateinit var jdbc: JdbcTemplate

    /** 탈퇴 경로의 카카오 연결 해제만 대체한다 — 나머지 탈퇴 처리(환불·삭제·익명화)는 실제 빈. */
    @MockitoBean lateinit var kakaoUnlinkPort: KakaoUnlinkPort

    @LocalServerPort var port: Int = 0

    companion object {
        const val SIGNATURE = """{"v":1,"g":1000,"s":[[100,200,110,210]]}"""
        val SIGNATURE_FIELD = "\"" + SIGNATURE.replace("\"", "\\\"") + "\""
        const val M = 1_000_000L
        const val MSG_INSUFFICIENT = "포인트가 부족해요"
        const val MSG_NOT_INTEGER = "걸 포인트는 정수로 입력해주세요"
        const val MSG_ALREADY_HANDLED = "이미 처리된 챌린지예요"
        const val MSG_BET_POINT = "걸 포인트를 1 이상 입력해주세요"
        const val MSG_PICK_FRIENDS = "함께할 친구를 골라주세요"
        const val MSG_FORFEIT_DEADLINE = "마감이 지나 기권할 수 없어요"
        const val MSG_NOT_IN_PROGRESS = "진행 중인 챌린지만 기권할 수 있어요"
        const val MSG_ALREADY_FORFEITED = "이미 기권한 챌린지예요"
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 'J'.code.toByte(), 'F'.code.toByte())

        private val kakaoSeq = AtomicLong(990_000_000L)
        private val photoRoot = Files.createTempDirectory("e2e-photo")

        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("challenge_e2e")
            .withUsername("test")
            .withPassword("test")

        @JvmStatic
        fun isDockerAvailable(): Boolean =
            runCatching { DockerClientFactory.instance().isDockerAvailable }.getOrDefault(false)

        @BeforeAll @JvmStatic
        fun startInfra() {
            if (!postgres.isRunning) postgres.start()
        }

        @AfterAll @JvmStatic
        fun stopInfra() {
            if (postgres.isRunning) postgres.stop()
            photoRoot.toFile().deleteRecursively()
        }

        @DynamicPropertySource @JvmStatic
        fun registerProps(registry: DynamicPropertyRegistry) {
            if (!postgres.isRunning) postgres.start()
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            registry.add("spring.flyway.url") { postgres.jdbcUrl }
            registry.add("spring.flyway.user") { postgres.username }
            registry.add("spring.flyway.password") { postgres.password }
            registry.add("jwt.secret") { "integration-test-jwt-secret-minimum-32-bytes-xxxxxx" }
            registry.add("kakao.api-base-url") { "http://localhost:0" }
            registry.add("kakao.admin-key") { "" }
            // 개발용 판정 엔드포인트(POST /dev/judge) — 테스트 로그인과 같은 fail-closed 조건.
            registry.add("challenge.dev.test-login.enabled") { "true" }
            // 자정 스케줄러가 시나리오 도중 끼어들지 않게 끈다 — 판정은 /dev/judge 로만.
            registry.add("challenge.result.batch.enabled") { "false" }
            registry.add("challenge.photo.storage-root") { photoRoot.toString() }
            // 셸에 GEMINI_* 가 있어도 외부 호출을 하지 않는다(NoOp = 통과).
            registry.add("gemini.api-key") { "" }
            registry.add("gemini.model") { "" }
        }
    }

    @AfterEach
    fun invariantsAndReset() {
        try {
            assertI1I2()
            assertI3()
        } finally {
            jdbc.execute("TRUNCATE TABLE users, challenges CASCADE")
        }
    }

    // ═══ S1 생성 — 잔액 < 판돈 / = 판돈 / 0P ═════════════════════════════

    @Test
    fun `S1 생성 - 잔액 부족은 700 미생성, 잔액 전액은 성공해 0, 0P 사용자는 포인트 내기 불가 TEXT 가능`() {
        val a = user("A", 9_999L)
        val b = user("B", M)
        val zero = user("Z", 0L)
        friends(a, b, zero)

        // 위치 증명 — 같은 요청이 토큰 없이 오면 SecurityFilter 가 bare 401 로 막는다(서비스 미도달, 상태 불변).
        unchanged("S1 토큰 없음") {
            val res = mockMvc.perform(
                post("/api/v1/challenges").contentType(MediaType.APPLICATION_JSON).content(createBody(listOf(b), pointBet(10_000L))),
            ).andReturn().response
            assertEquals(401, res.status)
        }

        // 잔액 < 판돈 → 700, 아무것도 안 남는다(I4).
        unchanged("S1 잔액 9,999 < 10,000") {
            val r = create(a, listOf(b), pointBet(10_000L))
            assertError(r, ResponseCode.SNACKBAR_ERROR, MSG_INSUFFICIENT)
        }
        assertEquals(0, count("SELECT COUNT(*) FROM challenges"))

        // 잔액 = 판돈 → 성공, 잔액 0.
        val id = createPoint(a, listOf(b), 9_999L)
        assertEquals(0L, points(a))
        assertEquals(0L, getJson(a, "/api/v1/users/me").path("points").asLong(), "/users/me 도 0")
        assertEquals(listOf("BET_LOCK|$a|-9999"), challengeLedger(id))
        assertEquals("PENDING", detail(a, id).path("status").asText())

        // 잔액 0 인 신청자가 1P 더 → 700.
        unchanged("S1 잔액 0 신청자 재신청") {
            assertError(create(a, listOf(b), pointBet(1L)), ResponseCode.SNACKBAR_ERROR, MSG_INSUFFICIENT)
        }

        // 0P 사용자 — 최소 금액 1 도 불가. 형식 오류(P19)는 잔액보다 먼저 걸린다(본문 검사 단계).
        unchanged("S1 0P 사용자 1P") {
            assertError(create(zero, listOf(b), pointBet(1L)), ResponseCode.SNACKBAR_ERROR, MSG_INSUFFICIENT)
        }
        unchanged("S1 0P 사용자 1.5P (P19)") {
            assertError(
                create(zero, listOf(b), """"betType":"POINT","betContent":null,"betPoint":1.5"""),
                ResponseCode.SNACKBAR_ERROR, MSG_NOT_INTEGER,
            )
        }
        // TEXT 내기는 포인트와 무관 — 0P 도 걸 수 있고 원장이 생기지 않는다.
        val text = create(zero, listOf(b), """"betType":"TEXT","betContent":"치킨","betPoint":null""")
        assertEquals(ResponseCode.SUCCESS, text.path("code").asInt(), text.toString())
        assertEquals(0L, points(zero))
        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ?", zero))
    }

    // ═══ S2 생성 동시 2건 ═══════════════════════════════════════════════

    /** 같은 신청자가 잔액 1건분으로 서로 다른 상대에게 동시에 2건 — 실제 HTTP 병렬. 3라운드 반복. */
    @Test
    fun `S2 생성 동시 - 같은 사용자 동시 생성 2건 중 정확히 1건만 성공한다`() {
        repeat(3) { round ->
            val a = user("A$round", 10_000L)
            val b = user("B$round", M)
            val c = user("C$round", M)
            friends(a, b, c)
            val challengesBefore = count("SELECT COUNT(*) FROM challenges")
            val notificationsBefore = count("SELECT COUNT(*) FROM notifications")

            val results = parallelHttp(
                a,
                listOf(b, c).map { opp ->
                    "POST" to ("/api/v1/challenges" to createBody(listOf(opp), pointBet(10_000L)))
                },
            )

            assertEquals(
                listOf(ResponseCode.SUCCESS, ResponseCode.SNACKBAR_ERROR),
                results.map { it.path("code").asInt() }.sorted(),
                "round $round: $results",
            )
            assertEquals(MSG_INSUFFICIENT, results.single { it.path("code").asInt() != 200 }.path("message").asText())
            // 실패한 쪽은 챌린지·참가자·계약서·알림·원장을 하나도 남기지 않았다(I4).
            assertEquals(challengesBefore + 1, count("SELECT COUNT(*) FROM challenges"), "round $round")
            val createdId = results.single { it.path("code").asInt() == 200 }.path("data").path("challengeId").asLong()
            assertEquals(2, count("SELECT COUNT(*) FROM challenge_participants WHERE challenge_id = ?", createdId))
            assertEquals(1, count("SELECT COUNT(*) FROM contracts WHERE challenge_id = ?", createdId))
            assertEquals(notificationsBefore + 1, count("SELECT COUNT(*) FROM notifications"), "알림은 성공한 1건분")
            assertEquals(0L, points(a))
            assertEquals(1, count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ? AND reason = 'BET_LOCK'", a))
        }
    }

    // ═══ S3 수락(1:1) 부족 → 거절 → 환불 ═════════════════════════════════

    @Test
    fun `S3 수락 1대1 - 수락자 부족은 705 서명 없음, 거절하면 파기되고 신청자 환불`() {
        val a = user("A", M)
        val b = user("B", M)
        friends(a, b)
        val id = createPoint(a, listOf(b), 10_000L)
        assertEquals(M - 10_000L, points(a))
        // N7 §2 — 생성 때는 충분해야 걸린다. 생성 뒤 B 잔액이 줄어든 경로로 수락 부족(705)을 만든다.
        setBalance(b, 5_000L)

        unchanged("S3 수락자 잔액 5,000 < 10,000") {
            assertError(accept(b, id), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_INSUFFICIENT)
        }
        val d = detail(a, id)
        assertEquals("WAITING", resp(d, b))
        assertEquals(10_000L, d.path("pot").asLong())

        assertEquals("REJECTED", ok(reject(b, id)).path("status").asText())
        assertEquals(M, points(a), "신청자 환불")
        assertEquals(5_000L, points(b), "거절자는 묶인 적이 없다")
        assertEquals(listOf("BET_LOCK|$a|-10000", "BET_REFUND|$a|10000"), challengeLedger(id))

        // 파기 뒤의 수락·거절은 705 이미 처리 — 아무것도 바뀌지 않는다.
        unchanged("S3 파기 뒤 재수락") { assertError(accept(b, id), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_ALREADY_HANDLED) }
    }

    // ═══ S4 수락(그룹) 1명 부족 → G29 ══════════════════════════════════════

    @Test
    fun `S4 수락 그룹 - 1명만 부족하면 그 사람만 불가, 거절 시 남은 사람끼리 진행하고 묶인 금액이 정확하다`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        val d = user("D", M)
        friends(a, b, c, d)

        val id = createPoint(a, listOf(b, c, d), 10_000L)
        setBalance(c, 5_000L) // N7 §2 — 생성 뒤 잔액 변동으로 C 부족
        assertEquals("PENDING", ok(accept(b, id)).path("status").asText())
        unchanged("S4 C 잔액 부족") {
            assertError(accept(c, id), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_INSUFFICIENT)
        }
        assertEquals("PENDING", ok(accept(d, id)).path("status").asText(), "C 가 아직 WAITING")
        // G29 — C 의 거절이 마지막 응답, 서명 3명 ≥ 2 → 남은 사람끼리 시작.
        assertEquals("IN_PROGRESS", ok(reject(c, id)).path("status").asText())

        val det = detail(a, id)
        assertEquals("REJECTED", resp(det, c))
        assertEquals(30_000L, det.path("pot").asLong(), "판돈 = 서명 3명 × 10,000")
        assertEquals(listOf("BET_LOCK|$a|-10000", "BET_LOCK|$b|-10000", "BET_LOCK|$d|-10000"), challengeLedger(id))
        assertEquals(5_000L, points(c))
        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ? AND challenge_id IS NOT NULL", c))

        // 변형 — 3인 판에서 B 부족 + C 거절, 마지막에 B 거절 → WAITING 0 ∧ SIGNED 1 → 파기 + 신청자 환불.
        val b2 = user("B2", M)
        val c2 = user("C2", M)
        friends(a, b2, c2)
        val before = points(a)
        val id2 = createPoint(a, listOf(b2, c2), 2_000L)
        setBalance(b2, 1L) // N7 §2 — 생성 뒤 잔액 변동으로 B2 부족
        unchanged("S4 변형 B2 잔액 1") { assertError(accept(b2, id2), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_INSUFFICIENT) }
        assertEquals("PENDING", ok(reject(c2, id2)).path("status").asText())
        assertEquals("REJECTED", ok(reject(b2, id2)).path("status").asText())
        assertEquals(before, points(a))
        assertEquals(listOf("BET_LOCK|$a|-2000", "BET_REFUND|$a|2000"), challengeLedger(id2))
    }

    // ═══ S5 대기 중 잔액 변동 ═════════════════════════════════════════════

    @Test
    fun `S5 대기 중 변동 - 도전장 받은 뒤 다른 판에서 져서 부족해지면 수락 불가, 거절과 만료 각각 환불`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        val d = user("D", M)
        friends(a, b, c, d)

        val x = createPoint(a, listOf(b), 600_000L)   // → 거절 경로
        val x2 = createPoint(d, listOf(b), 600_000L)  // → 만료 경로
        // 다른 판 Y: B 가 500,000 을 걸고 진다.
        val y = createPoint(c, listOf(b), 500_000L)
        assertEquals("IN_PROGRESS", ok(accept(b, y)).path("status").asText())
        verify(c, y)
        passDeadline(y)
        assertEquals(1, judgeNow(a).path("judged").asInt())
        assertEquals("LOSE", outcome(detail(b, y), b))
        assertEquals(500_000L, points(b), "진 판의 몫은 돌아오지 않는다")
        assertEquals(M - 500_000L + 1_000_000L, points(c))

        // 이제 B 는 600,000 짜리 두 도전장 모두 수락 불가.
        unchanged("S5 X 수락") { assertError(accept(b, x), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_INSUFFICIENT) }
        unchanged("S5 X2 수락") { assertError(accept(b, x2), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_INSUFFICIENT) }

        // 거절 경로.
        assertEquals("REJECTED", ok(reject(b, x)).path("status").asText())
        assertEquals(M, points(a))
        assertEquals(listOf("BET_LOCK|$a|-600000", "BET_REFUND|$a|600000"), challengeLedger(x))

        // 만료 경로 — 무응답으로 마감 → 배치가 EXPIRED + 환불.
        passDeadline(x2)
        val r = judgeNow(a)
        assertEquals(1, r.path("expired").asInt(), r.toString())
        assertEquals("EXPIRED", status(x2))
        assertEquals(M, points(d))
        assertEquals(listOf("BET_LOCK|$d|-600000", "BET_REFUND|$d|600000"), challengeLedger(x2))
        assertEquals(500_000L, points(b))
    }

    // ═══ S6 동시 수락 ═══════════════════════════════════════════════════

    @Test
    fun `S6 동시 수락 - 한 사람이 두 도전장을 동시에 수락하면 잔액 1건분이라 1건만 성공한다`() {
        repeat(3) { round ->
            val a = user("A$round", M)
            val b = user("B$round", 600_000L)
            val c = user("C$round", M)
            friends(a, b, c)
            val x = createPoint(a, listOf(b), 600_000L)
            val y = createPoint(c, listOf(b), 600_000L)
            val before = mapOf(x to challengeRows(x), y to challengeRows(y))

            val results = parallelHttp(
                b,
                listOf(x, y).map { id -> "POST" to ("/api/v1/challenges/$id/accept" to acceptBody(b)) },
            )

            assertEquals(
                listOf(ResponseCode.SUCCESS, ResponseCode.ONE_BUTTON_DIALOG_ERROR),
                results.map { it.path("code").asInt() }.sorted(),
                "round $round: $results",
            )
            assertEquals(MSG_INSUFFICIENT, results.single { it.path("code").asInt() != 200 }.path("message").asText())
            assertEquals(0L, points(b))
            assertEquals(1, count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ? AND reason = 'BET_LOCK'", b))
            val failed = listOf(x, y).single { status(it) == "PENDING" }
            assertEquals(before[failed], challengeRows(failed), "I4 — 실패한 수락의 챌린지는 서명·계약서·원장이 그대로")
            assertEquals("IN_PROGRESS", status(listOf(x, y).single { it != failed }))
        }
    }

    // ═══ S7 대기 종료 — 만료·취소·지금 시작 ═══════════════════════════════

    @Test
    fun `S7 대기 종료 - 만료 무응답, 신청 취소, 지금 시작 각각의 환불과 잔류 금액`() {
        val a = user("A", M)
        val b = user("B", M)
        // N7 §2 — C 는 ①②③ 생성 때 충분해야 초대할 수 있다. ③ 생성 뒤 5,000 으로 낮춘다(C 는 어느 판에도 서명하지 않는다).
        val c = user("C", M)
        val d = user("D", M)
        friends(a, b, c, d)

        // ① 만료 — B 서명, C 무응답.
        val exp = createPoint(a, listOf(b, c), 10_000L)
        ok(accept(b, exp))
        passDeadline(exp)
        assertEquals(1, judgeNow(a).path("expired").asInt())
        assertEquals("EXPIRED", status(exp))
        // point-ledger 에서 개정 — 만료 = 서명자 전원 환불(P13 현행)
        assertEquals(
            listOf("BET_LOCK|$a|-10000", "BET_LOCK|$b|-10000", "BET_REFUND|$a|10000", "BET_REFUND|$b|10000"),
            challengeLedger(exp),
        )
        unchanged("S7 만료 뒤 수락") { assertError(accept(c, exp), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_ALREADY_HANDLED) }

        // ② 신청 취소 — 서명자 전원 환불, 챌린지는 지워져도 원장은 남는다.
        val can = createPoint(a, listOf(b, c), 10_000L)
        ok(accept(b, can))
        unchanged("S7 남의 도전장 취소") { assertError(raw(delete("/api/v1/challenges/$can"), b), ResponseCode.SNACKBAR_ERROR, "내가 보낸 도전장이 아니에요") }
        ok(raw(delete("/api/v1/challenges/$can"), a))
        assertEquals(0, count("SELECT COUNT(*) FROM challenges WHERE id = ?", can))
        // point-ledger 에서 개정 — 취소 = 서명자 전원 환불(P13 현행)
        assertEquals(
            listOf("BET_LOCK|$a|-10000", "BET_LOCK|$b|-10000", "BET_REFUND|$a|10000", "BET_REFUND|$b|10000"),
            challengeLedger(can),
        )

        // ③ 지금 시작 — B 서명, C 부족 실패 후 무응답, D 무응답 → C·D 빠지고 A·B 몫만 묶인 채 진행.
        val st = createPoint(a, listOf(b, c, d), 10_000L)
        setBalance(c, 5_000L) // 생성 뒤 잔액 변동
        ok(accept(b, st))
        unchanged("S7 C 잔액 부족") { assertError(accept(c, st), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_INSUFFICIENT) }
        unchanged("S7 신청자 아닌 사람의 지금 시작") { assertError(raw(post("/api/v1/challenges/$st/start"), b), ResponseCode.SNACKBAR_ERROR, "신청자만 시작할 수 있어요") }
        assertEquals("IN_PROGRESS", ok(raw(post("/api/v1/challenges/$st/start"), a)).path("status").asText())
        val det = detail(a, st)
        assertEquals("REJECTED", resp(det, c))
        assertEquals("REJECTED", resp(det, d))
        // point-ledger 에서 개정 — 지금 시작: 빠진 WAITING 은 묶인 게 없어 원장 0, 서명자 몫은 판돈으로 잔류
        assertEquals(20_000L, det.path("pot").asLong())
        assertEquals(listOf("BET_LOCK|$a|-10000", "BET_LOCK|$b|-10000"), challengeLedger(st))
        unchanged("S7 시작 뒤 취소") { assertError(raw(delete("/api/v1/challenges/$st"), a), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_ALREADY_HANDLED) }
        unchanged("S7 시작 뒤 빠진 사람 수락") { assertError(accept(d, st), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_ALREADY_HANDLED) }

        assertEquals(M - 10_000L, points(a))
        assertEquals(M - 10_000L, points(b))
        assertEquals(5_000L, points(c))
        assertEquals(M, points(d))
    }

    // ═══ S8 진행 — 기권 ═════════════════════════════════════════════════

    @Test
    fun `S8 진행 - 1대1 기권 즉시 정산, 그룹 기권자 패 후 종료 때 정산, 마감 뒤 기권 705`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        friends(a, b, c)

        // ① 1:1 기권 — 즉시 COMPLETED, 상대가 판돈 전부.
        val one = createPoint(a, listOf(b), 10_000L)
        ok(accept(b, one))
        assertEquals("COMPLETED", ok(forfeit(a, one)).path("status").asText())
        assertEquals(mapOf(a to 0L, b to 20_000L), payouts(one))
        assertEquals(M - 10_000L, points(a))
        assertEquals(M + 10_000L, points(b))
        unchanged("S8 종료 뒤 기권") { assertError(forfeit(b, one), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_NOT_IN_PROGRESS) }

        // ② 그룹 기권 — 기권자 outcome 만 즉시 LOSE, payout 은 종료 전 null, 원장 지급 없음.
        val grp = createPoint(a, listOf(b, c), 10_000L)
        ok(accept(b, grp))
        ok(accept(c, grp))
        assertEquals("IN_PROGRESS", ok(forfeit(b, grp)).path("status").asText())
        val mid = detail(a, grp).path("participants").single { it.path("userId").asLong() == b }
        assertEquals("LOSE", mid.path("outcome").asText())
        assertTrue(mid.path("payout").isNull)
        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE challenge_id = ? AND reason = 'BET_PAYOUT'", grp))
        unchanged("S8 이중 기권") { assertError(forfeit(b, grp), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_ALREADY_FORFEITED) }
        verify(a, grp)
        verify(c, grp)
        passDeadline(grp)
        assertEquals(1, judgeNow(a).path("judged").asInt())
        // 남은 A·C 전원 인증 → DRAW, 기권자 몫까지 나눈다(P11).
        assertEquals(mapOf(a to 15_000L, b to 0L, c to 15_000L), payouts(grp))
        assertEquals(0L, burned(grp))

        // ③ 마감 뒤(판정 전) 기권 → 705, 아무것도 바뀌지 않는다. 판정은 배치가 미인증대로 한다.
        val late = createPoint(a, listOf(b), 3_000L)
        ok(accept(b, late))
        passDeadline(late)
        unchanged("S8 마감 뒤 기권") { assertError(forfeit(a, late), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_FORFEIT_DEADLINE) }
        assertEquals("IN_PROGRESS", status(late))
        assertEquals(1, judgeNow(a).path("judged").asInt())
        assertEquals(mapOf(a to 0L, b to 0L), payouts(late))
        assertEquals(6_000L, burned(late), "전원 미인증 → 소멸(P8 현행)")

        assertEquals(M - 10_000L + 5_000L - 3_000L, points(a))
        assertEquals(M + 10_000L - 10_000L - 3_000L, points(b))
        assertEquals(M + 5_000L, points(c))
    }

    // ═══ S9 판정 — 승/패/무/전원 실패/기권 섞임 ════════════════════════════

    @Test
    fun `S9 판정 - 한 번의 배치에서 승패 무승부 전원실패 기권섞임 판이 모두 I3 을 만족한다`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        val d = user("D", M)
        val e = user("E", M)
        friends(a, b, c, d, e)

        val win = createPoint(a, listOf(b), 1_000L).also { ok(accept(b, it)) }
        val draw = createPoint(c, listOf(d), 1_000L).also { ok(accept(d, it)) }
        val allFail = createPoint(b, listOf(c), 1_000L).also { ok(accept(c, it)) }
        val five = createPoint(a, listOf(b, c, d, e), 1_001L).also { id -> listOf(b, c, d, e).forEach { ok(accept(it, id)) } }
        val forfeitFail = createPoint(a, listOf(d, e), 1_000L).also { id -> listOf(d, e).forEach { ok(accept(it, id)) } }
        listOf(win, draw, allFail, five, forfeitFail).forEach { assertEquals("IN_PROGRESS", status(it)) }

        verify(a, win)
        verify(c, draw); verify(d, draw)
        assertEquals("IN_PROGRESS", ok(forfeit(b, five)).path("status").asText())
        verify(a, five); verify(c, five)
        assertEquals("IN_PROGRESS", ok(forfeit(d, forfeitFail)).path("status").asText())

        passDeadline(win, draw, allFail, five, forfeitFail)
        val r = judgeNow(a)
        assertEquals(5, r.path("judged").asInt(), r.toString())
        assertEquals(0, r.path("failed").asInt(), r.toString())

        assertEquals(mapOf(a to 2_000L, b to 0L), payouts(win))
        assertEquals(mapOf(c to 1_000L, d to 1_000L), payouts(draw))
        // point-ledger 에서 개정 — L4: 전원 실패도 소멸 없이 나눈다. 현행 P8 은 판돈 전체 소멸.
        assertEquals(mapOf(b to 0L, c to 0L), payouts(allFail))
        assertEquals(2_000L, burned(allFail)) // point-ledger 에서 개정
        // point-ledger 에서 개정 — L5: 현행 P9 는 판돈 5,005 ÷ 2 = 2,502, 나머지 1 은 문서 순서 첫 사람(신청자 A).
        assertEquals(mapOf(a to 2_503L, b to 0L, c to 2_502L, d to 0L, e to 0L), payouts(five))
        assertEquals(listOf("WIN", "LOSE", "WIN", "LOSE", "LOSE"), listOf(a, b, c, d, e).map { outcome(detail(a, five), it) })
        // point-ledger 에서 개정 — L4: 남은 사람 BOTH_LOSE + 기권자 판도 현행은 전부 소멸.
        assertEquals(mapOf(a to 0L, d to 0L, e to 0L), payouts(forfeitFail))
        assertEquals(3_000L, burned(forfeitFail)) // point-ledger 에서 개정

        assertEquals(M + 1_502L, points(a)) // point-ledger 에서 개정
        assertEquals(M - 3_001L, points(b)) // point-ledger 에서 개정
        assertEquals(M + 501L, points(c)) // point-ledger 에서 개정
        assertEquals(M - 2_001L, points(d)) // point-ledger 에서 개정
        assertEquals(M - 2_001L, points(e)) // point-ledger 에서 개정

        // 재실행 멱등 — 대상 없음, 원장 불변.
        unchanged("S9 배치 재실행") { assertEquals(0, judgeNow(a).path("judged").asInt()) }
    }

    // ═══ S10 탈퇴 ═══════════════════════════════════════════════════════

    @Test
    fun `S10 탈퇴 - 포인트 판이 대기 진행 중인 사용자 탈퇴는 O1 O2 O3 O4 대로 처리된다`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        val d = user("D", M)
        friends(a, b, c, d)

        val sent = createPoint(a, listOf(b, c), 10_000L).also { ok(accept(b, it)) }         // O1 보낸 PENDING
        val received = createPoint(c, listOf(a, b), 5_000L).also { ok(accept(a, it)) }     // O2 받아서 서명한 PENDING
        val running = createPoint(a, listOf(b), 7_000L).also { ok(accept(b, it)) }         // O3 진행 중(A 미인증)
        val winning = createPoint(c, listOf(a, d), 2_000L).also { id -> listOf(a, d).forEach { ok(accept(it, id)) } } // O4
        verify(b, running)
        verify(c, winning); verify(a, winning)

        ok(raw(delete("/api/v1/users/me"), a))
        assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String::class.java, a))

        // O1 — 보낸 PENDING 삭제 + 서명자 전원 환불.
        assertEquals(0, count("SELECT COUNT(*) FROM challenges WHERE id = ?", sent))
        assertEquals(
            listOf("BET_LOCK|$a|-10000", "BET_LOCK|$b|-10000", "BET_REFUND|$a|10000", "BET_REFUND|$b|10000"),
            challengeLedger(sent),
        )
        // O2 — 받아서 서명한 PENDING 은 그대로(A 몫 묶인 채).
        assertEquals("PENDING", status(received))
        // O3 — 진행 중은 자동 기권 없이 그대로.
        assertEquals("IN_PROGRESS", status(running))
        assertEquals(false, jdbc.queryForObject("SELECT forfeited FROM challenge_participants WHERE challenge_id = ? AND user_id = ?", Boolean::class.java, running, a))
        assertEquals(M - 5_000L - 7_000L - 2_000L, points(a))

        unchanged("S10 탈퇴 재요청(멱등)") { ok(raw(delete("/api/v1/users/me"), a)) }

        passDeadline(received, running, winning)
        val r = judgeNow(b)
        assertEquals(2, r.path("judged").asInt(), r.toString())
        assertEquals(1, r.path("expired").asInt(), r.toString())

        // point-ledger 에서 개정 — O2 받은 PENDING 이 만료되면 탈퇴자 몫도 환불(탈퇴 계정에 쌓임)
        assertEquals(
            listOf("BET_LOCK|$a|-5000", "BET_LOCK|$c|-5000", "BET_REFUND|$a|5000", "BET_REFUND|$c|5000"),
            challengeLedger(received),
        )
        // point-ledger 에서 개정 — O3 미인증 판정: 탈퇴자 패, 상대가 판돈 전부
        assertEquals(mapOf(a to 0L, b to 14_000L), payouts(running))
        // point-ledger 에서 개정 — O4 탈퇴자도 판정값대로 지급(사실상 소멸). 나머지 없음.
        assertEquals(mapOf(c to 3_000L, a to 3_000L, d to 0L), payouts(winning))

        assertEquals(M - 14_000L + 5_000L + 3_000L, points(a)) // point-ledger 에서 개정 — 탈퇴 계정 잔액(아무도 못 씀)
        assertEquals(M - 7_000L + 14_000L, points(b)) // point-ledger 에서 개정
        assertEquals(M + 1_000L, points(c)) // point-ledger 에서 개정
        assertEquals(M - 2_000L, points(d)) // point-ledger 에서 개정
    }

    // ═══ S11 걸 수 있는지 (notification-landing N7) ═══════════════════════

    @Test
    fun `S11 걸 수 있는지 - 조회는 잔액 ≥ betPoint 불리언만, 생성은 초대자 부족이면 이름 포함 700 이고 아무것도 남지 않는다`() {
        val a = user("A", M)
        val jiyeon = user("지연", 9_999L)
        val soyoung = user("소영", 5_000L)
        val minsu = user("민수", 10_000L)
        val stranger = user("남", M)
        friends(a, jiyeon, soyoung, minsu)

        // ① 조회(§1) — 실DB. 요청 순서 그대로, 경계(= betPoint)는 true. 조회는 아무것도 쓰지 않는다(I4).
        unchanged("S11 조회") {
            val d = ok(eligibility(a, "betPoint=10000&userIds=$soyoung,$minsu,$jiyeon"))
            assertEquals(10_000L, d.path("betPoint").asLong())
            assertEquals(
                listOf("$soyoung|false", "$minsu|true", "$jiyeon|false"),
                d.path("items").map { "${it.path("userId").asLong()}|${it.path("canBet").asBoolean()}" },
            )
            assertEquals(setOf("userId", "canBet"), d.path("items").first().fieldNames().asSequence().toSet(), "잔액 숫자 없음")
            assertEquals(d, ok(eligibility(a, "betPoint=10000&userIds=$soyoung&userIds=$minsu&userIds=$jiyeon")), "반복형도 같은 결과")
            assertEquals(listOf(true), ok(eligibility(a, "betPoint=9999&userIds=$jiyeon")).path("items").map { it.path("canBet").asBoolean() })
        }

        // 조회 에러 — 실 경로(파싱 → 서비스)에서 500 이 아니라 700, 계약 §1 표 순서.
        unchanged("S11 조회 에러") {
            assertError(eligibility(a, "betPoint=abc&userIds=$minsu"), ResponseCode.SNACKBAR_ERROR, MSG_BET_POINT)
            assertError(eligibility(a, "betPoint=1.5&userIds=$minsu"), ResponseCode.SNACKBAR_ERROR, MSG_BET_POINT)
            assertError(eligibility(a, "userIds=$minsu"), ResponseCode.SNACKBAR_ERROR, MSG_BET_POINT)
            assertError(eligibility(a, "betPoint=0&userIds=abc"), ResponseCode.SNACKBAR_ERROR, MSG_BET_POINT)
            assertError(eligibility(a, "betPoint=10000&userIds=abc"), ResponseCode.SNACKBAR_ERROR, MSG_PICK_FRIENDS)
            assertError(eligibility(a, "betPoint=10000&userIds=$minsu,x"), ResponseCode.SNACKBAR_ERROR, MSG_PICK_FRIENDS)
            assertError(eligibility(a, "betPoint=10000"), ResponseCode.SNACKBAR_ERROR, MSG_PICK_FRIENDS)
            assertError(eligibility(a, "betPoint=10000&userIds=$a"), ResponseCode.SNACKBAR_ERROR, "자기 자신에게는 챌린지를 걸 수 없어요")
            val notFriend = eligibility(a, "betPoint=10000&userIds=$minsu,$stranger")
            assertError(notFriend, ResponseCode.SNACKBAR_ERROR, "친구에게만 챌린지를 걸 수 있어요")
            assertTrue(!notFriend.has("data"), "친구 아닌 사람이 섞이면 canBet 을 하나도 내리지 않는다")
        }

        // 토큰 없음 → SecurityFilter 의 401.
        assertEquals(
            401,
            mockMvc.perform(get("/api/v1/challenges/bet-eligibility?betPoint=10000&userIds=$minsu")).andReturn().response.status,
        )

        // ② 생성(§2) — 초대자 1명 부족 → 이름 포함 700, 챌린지·계약서·알림·원장 미생성, 신청자 잔액 불변(I4).
        unchanged("S11 생성 초대자 1명 부족") {
            assertError(create(a, listOf(minsu, jiyeon), pointBet(10_000L)), ResponseCode.SNACKBAR_ERROR, "지연님의 포인트가 부족해서 걸 수 없어요")
        }
        // 여러 명 — 붙여 쓴 가운뎃점, 초대 순.
        unchanged("S11 생성 초대자 여러 명 부족") {
            assertError(
                create(a, listOf(soyoung, minsu, jiyeon), pointBet(10_000L)),
                ResponseCode.SNACKBAR_ERROR, "소영·지연님의 포인트가 부족해서 걸 수 없어요",
            )
        }
        // 초대자·신청자 동시 부족 → 초대자 문구(신청자 차감 앞).
        val poor = user("P", 0L)
        friends(poor, jiyeon)
        unchanged("S11 생성 초대자·신청자 동시 부족") {
            assertError(create(poor, listOf(jiyeon), pointBet(10_000L)), ResponseCode.SNACKBAR_ERROR, "지연님의 포인트가 부족해서 걸 수 없어요")
        }
        assertEquals(0, count("SELECT COUNT(*) FROM challenges"))
        assertEquals(M, points(a))

        // TEXT 는 초대자 잔액을 보지 않는다.
        val text = create(a, listOf(soyoung), """"betType":"TEXT","betContent":"치킨","betPoint":null""")
        assertEquals(ResponseCode.SUCCESS, text.path("code").asInt(), text.toString())

        // 경계 — 초대자 잔액 = betPoint 면 걸린다. 초대자는 생성 때 차감되지 않는다.
        val id = createPoint(a, listOf(minsu), 10_000L)
        assertEquals(M - 10_000L, points(a))
        assertEquals(10_000L, points(minsu))
        assertEquals(listOf("BET_LOCK|$a|-10000"), challengeLedger(id))
    }

    // ═══ 불변식 ═════════════════════════════════════════════════════════

    /** I1 모든 사용자 잔액 ≥ 0 · I2 잔액 = Σ원장. */
    private fun assertI1I2() {
        jdbc.queryForList(
            "SELECT u.id, u.points, COALESCE((SELECT SUM(l.amount) FROM point_ledger l WHERE l.user_id = u.id), 0) AS total FROM users u",
        ).forEach {
            val p = (it["points"] as Number).toLong()
            assertTrue(p >= 0, "I1 — 사용자 ${it["id"]} 잔액 음수: $p")
            assertEquals(p, (it["total"] as Number).toLong(), "I2 — 사용자 ${it["id"]} points = Σ원장")
        }
    }

    /**
     * I3 — 판마다 `−ΣBET_LOCK = ΣBET_PAYOUT + ΣBET_REFUND + burned + 묶인 잔여`.
     * 진행·대기 중이면 묶인 잔여 = SIGNED 수 × betPoint(지급·환불·소멸 0), 종료(COMPLETED/REJECTED/EXPIRED/삭제)면 0.
     */
    private fun assertI3() {
        val rows = jdbc.queryForList(
            """
            SELECT l.challenge_id AS cid,
                   -COALESCE(SUM(l.amount) FILTER (WHERE l.reason = 'BET_LOCK'), 0)  AS locked,
                   COALESCE(SUM(l.amount) FILTER (WHERE l.reason = 'BET_PAYOUT'), 0) AS paid,
                   COALESCE(SUM(l.amount) FILTER (WHERE l.reason = 'BET_REFUND'), 0) AS refunded,
                   c.status, c.bet_point, COALESCE(c.burned_point, 0) AS burned,
                   (SELECT COUNT(*) FROM challenge_participants p WHERE p.challenge_id = l.challenge_id AND p.signed_at IS NOT NULL) AS signed,
                   (SELECT COALESCE(SUM(p.payout), 0) FROM challenge_participants p WHERE p.challenge_id = l.challenge_id) AS payout_col
              FROM point_ledger l LEFT JOIN challenges c ON c.id = l.challenge_id
             WHERE l.challenge_id IS NOT NULL
             GROUP BY l.challenge_id, c.status, c.bet_point, c.burned_point
            """.trimIndent(),
        )
        rows.forEach {
            val cid = it["cid"]
            val locked = (it["locked"] as Number).toLong()
            val paid = (it["paid"] as Number).toLong()
            val refunded = (it["refunded"] as Number).toLong()
            val burned = (it["burned"] as Number).toLong()
            val held = locked - paid - refunded - burned
            when (val status = it["status"] as String?) {
                "PENDING", "IN_PROGRESS" -> {
                    val expectedHeld = (it["signed"] as Number).toLong() * (it["bet_point"] as Number).toLong()
                    assertEquals(expectedHeld, held, "I3 — 챌린지 $cid($status) 묶인 금액 = 서명자 × betPoint")
                    assertEquals(0L, paid + refunded + burned, "I3 — 챌린지 $cid($status) 는 아직 지급·환불·소멸이 없다")
                }
                null, "COMPLETED", "REJECTED", "EXPIRED" -> {
                    assertEquals(0L, held, "I3 — 챌린지 $cid(${status ?: "삭제"}) 종료 판 묶인 잔여 0: lock=$locked paid=$paid refund=$refunded burned=$burned")
                    if (status == "COMPLETED") {
                        assertEquals(paid, (it["payout_col"] as Number).toLong(), "I3 — 챌린지 $cid Σparticipants.payout = Σ원장 지급")
                    }
                }
                else -> error("알 수 없는 상태 $status (챌린지 $cid)")
            }
        }
        // 원장이 없는 POINT 챌린지는 없어야 한다(신청자는 생성 시 반드시 BET_LOCK).
        assertEquals(
            0,
            count("SELECT COUNT(*) FROM challenges c WHERE c.bet_type = 'POINT' AND NOT EXISTS (SELECT 1 FROM point_ledger l WHERE l.challenge_id = c.id AND l.reason = 'BET_LOCK')"),
            "I3 — BET_LOCK 없는 POINT 챌린지",
        )
        // 환불은 그 사람의 BET_LOCK 과 같은 금액으로만.
        assertEquals(
            0,
            count(
                "SELECT COUNT(*) FROM point_ledger r WHERE r.reason = 'BET_REFUND' AND NOT EXISTS " +
                    "(SELECT 1 FROM point_ledger k WHERE k.reason = 'BET_LOCK' AND k.challenge_id = r.challenge_id AND k.user_id = r.user_id AND k.amount = -r.amount)",
            ),
            "I3 — 묶지 않은 사람·금액의 환불",
        )
    }

    /** I4 — 실패할 요청 [block] 앞뒤로 DB 전체 상태(잔액·원장·참가자 응답·챌린지·계약서·인증·알림)가 같다. */
    private fun <T> unchanged(label: String, block: () -> T): T {
        val before = snapshot()
        val result = block()
        val after = snapshot()
        before.keys.forEach { k -> assertEquals(before[k], after[k], "I4 [$label] — $k 가 바뀌었다") }
        return result
    }

    private fun snapshot(): Map<String, List<String>> = mapOf(
        "users" to strings("SELECT id || '|' || points || '|' || status FROM users ORDER BY id"),
        "ledger" to strings("SELECT id || '|' || user_id || '|' || COALESCE(challenge_id::text, '-') || '|' || reason || '|' || amount FROM point_ledger ORDER BY id"),
        "challenges" to strings("SELECT id || '|' || status || '|' || COALESCE(burned_point::text, '-') || '|' || deadline || '|' || COALESCE(completed_at::text, '-') FROM challenges ORDER BY id"),
        "participants" to strings(
            "SELECT challenge_id || '|' || user_id || '|' || COALESCE(signed_at::text, '-') || '|' || rejected || '|' || forfeited || '|' || " +
                "COALESCE(outcome, '-') || '|' || COALESCE(payout::text, '-') || '|' || COALESCE(mission, '-') || '|' || (signature_data IS NOT NULL) " +
                "FROM challenge_participants ORDER BY challenge_id, user_id",
        ),
        "contracts" to strings("SELECT challenge_id || '|' || md5(content) || '|' || is_finalized FROM contracts ORDER BY challenge_id"),
        "verifications" to strings("SELECT challenge_id || '|' || user_id || '|' || status FROM verifications ORDER BY challenge_id, user_id"),
        "notifications" to strings("SELECT COUNT(*)::text FROM notifications"),
    )

    /** 챌린지 한 판의 서명·계약서·원장 상태 (S6 — 어느 쪽이 실패할지 모르는 병렬 요청의 I4). */
    private fun challengeRows(id: Long): List<String> =
        strings(
            "SELECT 'p|' || user_id || '|' || COALESCE(signed_at::text, '-') || '|' || rejected || '|' || COALESCE(mission, '-') FROM challenge_participants WHERE challenge_id = $id ORDER BY user_id",
        ) + strings("SELECT 'c|' || status FROM challenges WHERE id = $id") +
            strings("SELECT 'k|' || md5(content) || '|' || is_finalized FROM contracts WHERE challenge_id = $id") +
            strings("SELECT 'l|' || user_id || '|' || reason || '|' || amount FROM point_ledger WHERE challenge_id = $id ORDER BY id")

    // ═══ API 헬퍼 ═══════════════════════════════════════════════════════

    private fun pointBet(amount: Long) = """"betType":"POINT","betContent":null,"betPoint":$amount"""

    private fun createBody(invitees: List<Long>, betFields: String) =
        """{"opponentIds":${invitees.joinToString(",", "[", "]")},"myMission":"운동",$betFields,""" +
            """"challengeDate":"${KstTime.today()}","signature":$SIGNATURE_FIELD}"""

    private fun acceptBody(userId: Long) = """{"myMission":"미션$userId","signature":$SIGNATURE_FIELD}"""

    private fun create(by: Long, invitees: List<Long>, betFields: String): JsonNode =
        raw(post("/api/v1/challenges").contentType(MediaType.APPLICATION_JSON).content(createBody(invitees, betFields)), by)

    private fun createPoint(by: Long, invitees: List<Long>, amount: Long): Long =
        ok(create(by, invitees, pointBet(amount))).path("challengeId").asLong()

    private fun eligibility(by: Long, query: String): JsonNode =
        raw(get("/api/v1/challenges/bet-eligibility?$query"), by)

    private fun accept(userId: Long, id: Long): JsonNode =
        raw(post("/api/v1/challenges/$id/accept").contentType(MediaType.APPLICATION_JSON).content(acceptBody(userId)), userId)

    private fun reject(userId: Long, id: Long): JsonNode = raw(post("/api/v1/challenges/$id/reject"), userId)
    private fun forfeit(userId: Long, id: Long): JsonNode = raw(post("/api/v1/challenges/$id/forfeit"), userId)
    private fun detail(userId: Long, id: Long): JsonNode = ok(raw(get("/api/v1/challenges/$id"), userId))
    private fun getJson(userId: Long, path: String): JsonNode = ok(raw(get(path), userId))

    /** 실제 인증 제출 API — JPEG 매직 바이트를 실은 multipart. */
    private fun verify(userId: Long, id: Long) {
        val r = raw(multipart("/api/v1/challenges/$id/verification").file(MockMultipartFile("photo", "p.jpg", "image/jpeg", JPEG)), userId)
        assertEquals("VERIFIED", ok(r).path("status").asText(), r.toString())
    }

    /** 자정 배치와 같은 `ChallengeJudgementRunner.run()` — 개발용 엔드포인트(fail-closed)로 부른다. */
    private fun judgeNow(asUser: Long): JsonNode = ok(raw(post("/api/v1/dev/judge"), asUser))

    /** (b) 마감 넘기기 — play.sh judge 와 같다: 어제 날짜로 옮기면 마감 = 오늘 00:00 ≤ 지금. */
    private fun passDeadline(vararg ids: Long) {
        val today = KstTime.today()
        ids.forEach { id ->
            assertEquals(1, jdbc.update("UPDATE challenges SET challenge_date = ?, deadline = ? WHERE id = ?", today.minusDays(1), today.atStartOfDay(), id))
        }
    }

    private fun raw(b: MockHttpServletRequestBuilder, userId: Long): JsonNode {
        val body = mockMvc.perform(b.header("Authorization", "Bearer ${jwtTokenProvider.generateAccessToken(userId)}"))
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        return mapper.readTree(body)
    }

    private fun ok(root: JsonNode): JsonNode {
        assertEquals(ResponseCode.SUCCESS, root.path("code").asInt(), "실패 응답: $root")
        return root.path("data")
    }

    private fun assertError(root: JsonNode, code: Int, message: String) {
        assertEquals(code, root.path("code").asInt(), root.toString())
        assertEquals(message, root.path("message").asText(), root.toString())
    }

    /** 같은 사용자의 요청 여러 건을 실제 Tomcat 포트로 동시에 쏜다(래치로 출발을 맞춘다). */
    private fun parallelHttp(userId: Long, requests: List<Pair<String, Pair<String, String>>>): List<JsonNode> {
        val client = HttpClient.newHttpClient()
        val token = jwtTokenProvider.generateAccessToken(userId)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(requests.size)
        try {
            val futures = requests.map { (method, pathBody) ->
                pool.submit<JsonNode> {
                    start.await()
                    val req = HttpRequest.newBuilder(URI.create("http://localhost:$port${pathBody.first}"))
                        .header("Authorization", "Bearer $token")
                        .header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(pathBody.second))
                        .build()
                    mapper.readTree(client.send(req, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8)).body())
                }
            }
            start.countDown()
            return futures.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    // ═══ DB 읽기 / 준비 ═════════════════════════════════════════════════

    private fun resp(detail: JsonNode, userId: Long): String =
        detail.path("participants").single { it.path("userId").asLong() == userId }.path("response").asText()

    private fun outcome(detail: JsonNode, userId: Long): String =
        detail.path("participants").single { it.path("userId").asLong() == userId }.path("outcome").asText()

    private fun status(id: Long): String =
        jdbc.queryForObject("SELECT status FROM challenges WHERE id = ?", String::class.java, id)!!

    private fun points(userId: Long): Long =
        jdbc.queryForObject("SELECT points FROM users WHERE id = ?", Long::class.java, userId)!!

    private fun challengeLedger(challengeId: Long): List<String> = jdbc.query(
        "SELECT reason, user_id, amount FROM point_ledger WHERE challenge_id = ? ORDER BY reason, user_id",
        { rs, _ -> "${rs.getString(1)}|${rs.getLong(2)}|${rs.getLong(3)}" },
        challengeId,
    )

    private fun payouts(challengeId: Long): Map<Long, Long?> = jdbc.query(
        "SELECT user_id, payout FROM challenge_participants WHERE challenge_id = ? AND signed_at IS NOT NULL",
        { rs, _ -> rs.getLong(1) to (rs.getObject(2) as Number?)?.toLong() },
        challengeId,
    ).toMap()

    private fun burned(challengeId: Long): Long =
        jdbc.queryForObject("SELECT burned_point FROM challenges WHERE id = ?", Long::class.java, challengeId)!!

    private fun count(sql: String, vararg args: Any): Int = jdbc.queryForObject(sql, Int::class.java, *args)!!

    private fun strings(sql: String): List<String> = jdbc.queryForList(sql, String::class.java)

    /** (a) 사용자 행 + 잔액. 잔액은 지급 행 1개로 — points = Σ원장 이 처음부터 성립한다(0P 는 지급 행 없음). */
    private fun user(nickname: String, balance: Long): Long {
        val id = jdbc.queryForObject(
            "INSERT INTO users (kakao_id, nickname, status, created_at, updated_at) VALUES (?, ?, 'ACTIVE', LOCALTIMESTAMP, LOCALTIMESTAMP) RETURNING id",
            Long::class.java, kakaoSeq.incrementAndGet(), nickname,
        )!!
        setBalance(id, balance)
        return id
    }

    /** play.sh cmd_balance 와 같은 방식 — 지급 행 금액을 `목표 − Σ(챌린지 원장)` 으로 역산한다. */
    private fun setBalance(userId: Long, target: Long) {
        val bet = jdbc.queryForObject(
            "SELECT COALESCE(SUM(amount), 0) FROM point_ledger WHERE user_id = ? AND challenge_id IS NOT NULL", Long::class.java, userId,
        )!!
        val grant = target - bet
        require(grant >= 0) { "목표 $target 는 지급액이 음수가 된다" }
        jdbc.update("DELETE FROM point_ledger WHERE user_id = ? AND challenge_id IS NULL", userId)
        if (grant > 0) {
            jdbc.update("INSERT INTO point_ledger (user_id, challenge_id, reason, amount, created_at) VALUES (?, NULL, 'SIGNUP_GRANT', ?, LOCALTIMESTAMP)", userId, grant)
        }
        jdbc.update("UPDATE users SET points = ? WHERE id = ?", target, userId)
    }

    /** (a) 친구 행 — 주어진 사용자 전원을 서로 친구로. */
    private fun friends(vararg ids: Long) {
        ids.forEachIndexed { i, x ->
            ids.drop(i + 1).forEach { y ->
                if (count("SELECT COUNT(*) FROM friendships WHERE (requester_id = ? AND receiver_id = ?) OR (requester_id = ? AND receiver_id = ?)", x, y, y, x) == 0) {
                    jdbc.update(
                        "INSERT INTO friendships (requester_id, receiver_id, status, created_at, accepted_at) VALUES (?, ?, 'ACCEPTED', LOCALTIMESTAMP, LOCALTIMESTAMP)",
                        x, y,
                    )
                }
            }
        }
    }
}
