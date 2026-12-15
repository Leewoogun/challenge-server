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
import org.mockito.Mockito
import org.slf4j.LoggerFactory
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
 * e2e-harness 2단계 — **포인트 부족 전 생애** 실DB 시나리오 (S1~S15). point-ledger T-B5 — S12 정산 · S13 탈퇴 차단 · S14 L14 추가.
 * L19 — S15 받았어요로 잔액 음수 → 포인트 판 차단 → 진행 판 종료(판정 성공)로 회복. I1 은 L19 로 재정의([assertI1I2]).
 *
 * 실제 Postgres(Testcontainers) + Flyway V1~V19 + 전체 Spring 컨텍스트. 상태는 **API 로만** 만든다:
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
 * 매 시나리오 끝([AfterEach])에 불변식 I1~I3·I5 를, 실패한 요청마다 [unchanged] 로 I4 를 단언한다.
 * point-ledger L4·L5(소멸 없음, 쌍별 BET_RELEASE + BET_TRANSFER) 반영 — 해당 줄에 `// point-ledger L4·L5 반영`.
 * S10(탈퇴)은 point-ledger T-B4(L11~L13)로 흐름이 바뀌어 개정했다 — 서명한 대기·진행 포인트 판(L13)·줄 돈(L11)이 있으면 705,
 *    받을 돈은 포기(L12, FORFEIT) 후 탈퇴. 옛 O1~O4(판이 탈퇴자 없이 끝남)는 L13 으로 도달하지 않는다.
 * 매 시나리오 끝 I4 스냅샷에 `point_settlements` 도 들어간다(같은 금액 재전송 200 = DB 무변화).
 *
 * `M`(1,000,000)은 시나리오 준비 잔액이다(지급 행 역산 — [setBalance]). 가입 지급액(L2 100,000)과 무관하다.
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
        const val MSG_WD_PAYABLE = "정산 후 탈퇴할 수 있어요"
        const val MSG_WD_POINT_GAME = "진행 중인 포인트 내기가 끝난 뒤 탈퇴할 수 있어요"
        const val MSG_WD_RECEIVABLE = "받을 돈을 포기해야 탈퇴할 수 있어요"
        const val MSG_AMOUNT_CHANGED = "금액이 바뀌었어요. 다시 확인해 주세요"
        const val MSG_EXPECTED_INVALID = "확인할 금액을 다시 확인해 주세요"
        const val MSG_NO_COUNTERPARTY = "상대를 찾을 수 없어요"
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
            assertI5()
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
        // point-ledger L4·L5 반영 — 변동 없음: 만료는 정산이 아니라 서명자 전원 환불(P13 유지), 장부(상대방) 행 없음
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
        // point-ledger L4·L5 반영 — 변동 없음: 취소 = 서명자 전원 환불(P13 유지), 장부(상대방) 행 없음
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
        // point-ledger L4·L5 반영 — 변동 없음: 지금 시작은 빠진 WAITING 이 묶인 게 없어 원장 0, 서명자 몫은 판돈으로 잔류(정산은 종료 때)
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
        assertEquals(listOf("$a→$b:10000"), transfers(one)) // point-ledger L4·L5 반영 — 기권자 몫이 상대에게(쌍 1건)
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
        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE challenge_id = ? AND reason <> 'BET_LOCK'", grp)) // point-ledger L4·L5 반영 — 종료 전 RELEASE·TRANSFER 0
        unchanged("S8 이중 기권") { assertError(forfeit(b, grp), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_ALREADY_FORFEITED) }
        verify(a, grp)
        verify(c, grp)
        passDeadline(grp)
        assertEquals(1, judgeNow(a).path("judged").asInt())
        // 남은 A·C 전원 인증 → DRAW, 기권자 몫까지 나눈다(P11).
        assertEquals(mapOf(a to 15_000L, b to 0L, c to 15_000L), payouts(grp))
        assertEquals(listOf("$b→$a:5000", "$b→$c:5000"), transfers(grp)) // point-ledger L4·L5 반영 — L5: 기권자 1명 몫 ÷ 2

        // ③ 마감 뒤(판정 전) 기권 → 705, 아무것도 바뀌지 않는다. 판정은 배치가 미인증대로 한다.
        val late = createPoint(a, listOf(b), 3_000L)
        ok(accept(b, late))
        passDeadline(late)
        unchanged("S8 마감 뒤 기권") { assertError(forfeit(a, late), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_FORFEIT_DEADLINE) }
        assertEquals("IN_PROGRESS", status(late))
        assertEquals(1, judgeNow(a).path("judged").asInt())
        // point-ledger L4·L5 반영 — L4: 전원 미인증(BOTH_LOSE)은 소멸 없이 기권하지 않은 전원(A·B)이 자기 몫을 돌려받는다.
        assertEquals(mapOf(a to 3_000L, b to 3_000L), payouts(late))
        assertEquals(emptyList<String>(), transfers(late))

        assertEquals(M - 10_000L + 5_000L, points(a)) // point-ledger L4·L5 반영 — late 판 3,000 이 돌아온다
        assertEquals(M + 10_000L - 10_000L, points(b)) // point-ledger L4·L5 반영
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
        assertEquals(listOf("$b→$a:1000"), transfers(win))
        assertEquals(mapOf(c to 1_000L, d to 1_000L), payouts(draw))
        assertEquals(emptyList<String>(), transfers(draw))
        // point-ledger L4·L5 반영 — L4: 전원 실패도 소멸 없이 기권하지 않은 전원(B·C)이 받는다 = 각자 자기 몫, 흐름 없음.
        assertEquals(mapOf(b to 1_000L, c to 1_000L), payouts(allFail))
        assertEquals(emptyList<String>(), transfers(allFail)) // point-ledger L4·L5 반영
        // point-ledger L4·L5 반영 — L5: 낸 사람(B·D·E) 1명 몫 1,001 ÷ 받는 사람 2(A·C) = 500, 나머지 1 은 문서 순서 첫 사람 A.
        assertEquals(mapOf(a to 1_001L + 3 * 501L, b to 0L, c to 1_001L + 3 * 500L, d to 0L, e to 0L), payouts(five))
        assertEquals(listOf("$b→$a:501", "$b→$c:500", "$d→$a:501", "$d→$c:500", "$e→$a:501", "$e→$c:500"), transfers(five))
        assertEquals(listOf("WIN", "LOSE", "WIN", "LOSE", "LOSE"), listOf(a, b, c, d, e).map { outcome(detail(a, five), it) })
        // point-ledger L4·L5 반영 — L4: 남은 사람 BOTH_LOSE + 기권자 → 기권하지 않은 A·E 가 기권자 D 몫을 500 씩.
        assertEquals(mapOf(a to 1_500L, d to 0L, e to 1_500L), payouts(forfeitFail))
        assertEquals(listOf("$d→$a:500", "$d→$e:500"), transfers(forfeitFail)) // point-ledger L4·L5 반영

        assertEquals(M + 1_000L + 1_503L + 500L, points(a)) // point-ledger L4·L5 반영 — win +1,000 · five +1,503 · forfeitFail +500
        assertEquals(M - 1_000L - 1_001L, points(b)) // point-ledger L4·L5 반영 — win −1,000 · allFail 0 · five −1,001
        assertEquals(M + 1_500L, points(c)) // point-ledger L4·L5 반영 — draw 0 · allFail 0 · five +1,500
        assertEquals(M - 1_001L - 1_000L, points(d)) // point-ledger L4·L5 반영 — draw 0 · five −1,001 · forfeitFail −1,000
        assertEquals(M - 1_001L + 500L, points(e)) // point-ledger L4·L5 반영 — five −1,001 · forfeitFail +500
        // 친구 장부(뷰) — 이 배치로 생긴 쌍별 금액. 예: A·B 는 win(+1,000) + five(+501).
        assertEquals(1_501L, friendBalance(a, b))
        assertEquals(-1_501L, friendBalance(b, a))
        assertEquals(1_001L, friendBalance(a, d)) // five 501 + forfeitFail 500

        // 재실행 멱등 — 대상 없음, 원장 불변.
        unchanged("S9 배치 재실행") { assertEquals(0, judgeNow(a).path("judged").asInt()) }
    }

    // ═══ S10 탈퇴 ═══════════════════════════════════════════════════════

    /**
     * point-ledger T-B4 개정 — 옛 S10(O1~O4: 대기·진행 포인트 판이 있어도 탈퇴되고 판은 탈퇴자 없이 끝난다)은 L11~L13 으로 바뀌었다.
     * 같은 네 판(보낸 PENDING · 받아 서명한 PENDING · 진행 중 미인증 · 진행 중 인증)을 시드로 두고:
     * ① 서명한 대기·진행 포인트 판이 있으면 탈퇴 불가(L13, 705, 카카오 연결 해제도 안 한다) → ② 판이 끝나 줄 돈이 생기면 불가(L11)
     * → ③ 정산하면 받을 돈 포기 확인(L12) → ④ forfeitReceivables=true 로 FORFEIT 후 탈퇴. 판 값(L4·L5)은 옛 S10 과 같다.
     */
    @Test
    fun `S10 탈퇴 - 서명한 대기 진행 포인트 판은 L13, 줄 돈은 L11 로 막히고 정산과 받을 돈 포기 뒤에야 탈퇴된다`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        val d = user("D", M)
        friends(a, b, c, d)

        val sent = createPoint(a, listOf(b, c), 10_000L).also { ok(accept(b, it)) }         // 보낸 PENDING(서명)
        val received = createPoint(c, listOf(a, b), 5_000L).also { ok(accept(a, it)) }     // 받아서 서명한 PENDING
        val running = createPoint(a, listOf(b), 7_000L).also { ok(accept(b, it)) }         // 진행 중(A 미인증)
        val winning = createPoint(c, listOf(a, d), 2_000L).also { id -> listOf(a, d).forEach { ok(accept(it, id)) } }
        verify(b, running)
        verify(c, winning); verify(a, winning)

        // ① L13 — 서명한 대기·진행 포인트 판(4건 모두 A 서명). 705, 아무것도 바뀌지 않고 카카오 연결도 그대로.
        val chk = ok(withdrawalCheck(a))
        assertEquals(false, chk.path("canWithdraw").asBoolean(true))
        assertEquals(listOf("POINT_GAME_IN_PROGRESS"), chk.path("blockers").map { it.asText() })
        assertEquals(
            listOf("$winning|IN_PROGRESS", "$running|IN_PROGRESS", "$received|PENDING", "$sent|PENDING"),
            chk.path("activePointChallenges").map { "${it.path("challengeId").asLong()}|${it.path("status").asText()}" },
            "id DESC",
        )
        unchanged("S10 L13 진행·대기 포인트 판") { assertError(withdraw(a, true), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_WD_POINT_GAME) }
        Mockito.verifyNoInteractions(kakaoUnlinkPort)

        // 판을 끝낸다 — 보낸 PENDING 은 신청자가 취소(서명자 전원 환불), 나머지는 마감·판정.
        ok(raw(delete("/api/v1/challenges/$sent"), a))
        assertEquals(
            listOf("BET_LOCK|$a|-10000", "BET_LOCK|$b|-10000", "BET_REFUND|$a|10000", "BET_REFUND|$b|10000"),
            challengeLedger(sent),
        )
        passDeadline(received, running, winning)
        val r = judgeNow(b)
        assertEquals(2, r.path("judged").asInt(), r.toString())
        assertEquals(1, r.path("expired").asInt(), r.toString())
        // 받아 서명한 PENDING 은 만료 — 서명자 전원 환불.
        assertEquals(
            listOf("BET_LOCK|$a|-5000", "BET_LOCK|$c|-5000", "BET_REFUND|$a|5000", "BET_REFUND|$c|5000"),
            challengeLedger(received),
        )
        // 미인증 A 패 — A 몫 7,000 이 B 에게(L4·L5). D 몫 2,000 ÷ 받는 사람 2(C·A) = 1,000 씩.
        assertEquals(mapOf(a to 0L, b to 14_000L), payouts(running))
        assertEquals(listOf("$a→$b:7000"), transfers(running))
        assertEquals(mapOf(c to 3_000L, a to 3_000L, d to 0L), payouts(winning))
        assertEquals(listOf("$d→$c:1000", "$d→$a:1000"), transfers(winning))

        // ② L11 — 줄 돈(B 에게 7,000). 받을 돈 포기(true)여도 줄 돈이 먼저 막는다.
        val chk2 = ok(withdrawalCheck(a))
        assertEquals(listOf("PAYABLE"), chk2.path("blockers").map { it.asText() })
        assertEquals(listOf("$b|7000"), chk2.path("payables").map { "${it.path("friend").path("userId").asLong()}|${it.path("amount").asLong()}" })
        assertEquals(listOf("$d|1000"), chk2.path("receivables").map { "${it.path("friend").path("userId").asLong()}|${it.path("amount").asLong()}" })
        assertEquals(1_000L, chk2.path("receivableTotal").asLong())
        assertEquals(0, chk2.path("activePointChallenges").size())
        unchanged("S10 L11 줄 돈") { assertError(withdraw(a, true), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_WD_PAYABLE) }
        Mockito.verifyNoInteractions(kakaoUnlinkPort)

        // 정산 — A 보냈어요 → B 받았어요(L10: A +7,000 / B −7,000).
        ok(settleSent(a, b))
        ok(settleConfirm(b, a, 7_000L))
        assertEquals(0L, friendBalance(a, b))

        // ③ L12 — 받을 돈만 남았다: 포기하지 않으면 705, 사전 확인은 탈퇴 가능(받을 돈은 차단이 아니다).
        val chk3 = ok(withdrawalCheck(a))
        assertEquals(true, chk3.path("canWithdraw").asBoolean(false))
        assertEquals(0, chk3.path("blockers").size())
        unchanged("S10 L12 받을 돈 미포기") { assertError(withdraw(a, null), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_WD_RECEIVABLE) }
        unchanged("S10 L12 받을 돈 포기 false") { assertError(withdraw(a, false), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_WD_RECEIVABLE) }
        Mockito.verifyNoInteractions(kakaoUnlinkPort)

        // ④ 포기 → FORFEIT 두 줄(탈퇴자 −1,000 / D +1,000) 후 기존 탈퇴.
        ok(withdraw(a, true))
        assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String::class.java, a))
        Mockito.verify(kakaoUnlinkPort, Mockito.times(1)).unlink(Mockito.anyLong())
        assertEquals(listOf("FORFEIT|$a|$d|-1000", "FORFEIT|$d|$a|1000"), forfeits())
        assertEquals(0L, friendBalance(a, d))
        assertEquals(0L, friendBalance(d, a))

        unchanged("S10 탈퇴 재요청(멱등)") { ok(withdraw(a, null)) }

        assertEquals(M, points(a)) // 묶인 것 0 · 장부 0 — 판에서 오간 돈은 정산(+7,000)·포기(−1,000)로 원래대로
        assertEquals(M, points(b)) // running +7,000 → 받았어요 −7,000(L10)
        assertEquals(M + 1_000L, points(c))
        assertEquals(M - 1_000L, points(d)) // winning −1,000 · A 의 포기 +1,000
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

    // ═══ S12 정산 (point-ledger 계약 §1~§4) ═════════════════════════════

    /**
     * §1 정렬 — 🔴 시드가 **두 정렬 축을 갈라놓는다**: |balance| 만으로 정렬하면 F1(50,000)·F5(50,000)·F4(30,000) 가 위로 가고,
     * 할 일 축만(+ userId)으로 정렬하면 F2(id 작음)가 F3 보다 먼저 온다. 기대 순서 F3 → F2 → F1 → F5 → F4 는
     * ① 할 일(F3 보낼 일 · F2 확인할 일) → ② |balance|(F3 2,000 > F2 1,000 · F1·F5 50,000 > F4 30,000) → ③ userId(F1 < F5)
     * 세 축을 **모두** 적용해야만 나온다. 사용자 생성 순서(= id 순)는 F1~F5 라 id 순 정렬과도 다르다.
     */
    @Test
    fun `S12a 장부 목록 - 할 일 먼저, 금액 큰 순, id 순이고 합계와 confirmAmount 가 서버 값이다`() {
        val v = user("V", M)
        val f1 = user("F1", M) // V 가 받을 50,000 — 상대 안 보냄(할 일 없음)
        val f2 = user("F2", M) // V 가 받을 1,000 — 상대가 보냄(할 일: 확인)
        val f3 = user("F3", M) // V 가 줄 2,000 — 아직 안 보냄(할 일: 보내기)
        val f4 = user("F4", M) // V 가 줄 30,000 — 보냄(할 일 없음)
        val f5 = user("F5", M) // V 가 줄 50,000 — 보냄(할 일 없음)
        friends(v, f1, f2, f3, f4, f5)

        val games = listOf(
            game(winner = v, loser = f1, amount = 50_000L),
            game(winner = v, loser = f2, amount = 1_000L),
            game(winner = f3, loser = v, amount = 2_000L),
            game(winner = f4, loser = v, amount = 30_000L),
            game(winner = f5, loser = v, amount = 50_000L),
        )
        passDeadline(*games.toLongArray())
        assertEquals(5, judgeNow(v).path("judged").asInt())
        ok(settleSent(f2, v))
        ok(settleSent(v, f4))
        ok(settleSent(v, f5))

        val list = ok(ledgerList(v))
        assertEquals(51_000L, list.path("receivableTotal").asLong())
        assertEquals(82_000L, list.path("payableTotal").asLong())
        assertEquals(
            listOf("$f3|-2000", "$f2|1000", "$f1|50000", "$f5|-50000", "$f4|-30000"),
            list.path("items").map { "${it.path("friend").path("userId").asLong()}|${it.path("balance").asLong()}" },
        )
        val byId = list.path("items").associateBy { it.path("friend").path("userId").asLong() }
        assertEquals(setOf("friend", "balance", "sentAmount", "sentAt", "confirmAmount", "remainingAfterConfirm", "pointsAfterConfirm"), keys(byId.getValue(f1)))
        assertEquals(setOf("userId", "nickname", "profileImageUrl"), keys(byId.getValue(f1).path("friend")))
        assertEquals("F1", byId.getValue(f1).path("friend").path("nickname").asText())
        // 받을 쪽: confirmAmount = L9, 줄 쪽: null. sentAmount 는 양쪽에게 보인다(방향은 balance 부호).
        assertEquals(50_000L, byId.getValue(f1).path("confirmAmount").asLong())
        assertTrue(byId.getValue(f1).path("sentAmount").isNull)
        assertEquals(1_000L, byId.getValue(f2).path("sentAmount").asLong())
        assertEquals(1_000L, byId.getValue(f2).path("confirmAmount").asLong())
        assertEquals(0L, byId.getValue(f2).path("remainingAfterConfirm").asLong())
        assertTrue(byId.getValue(f3).path("confirmAmount").isNull && byId.getValue(f3).path("remainingAfterConfirm").isNull)
        // pointsAfterConfirm(L19) = 지금 내 잔액 − 이 친구 confirmAmount, 항목마다 독립. 줄 쪽은 null.
        assertEquals(points(v) - 50_000L, byId.getValue(f1).path("pointsAfterConfirm").asLong())
        assertEquals(points(v) - 1_000L, byId.getValue(f2).path("pointsAfterConfirm").asLong())
        assertTrue(byId.getValue(f3).path("pointsAfterConfirm").isNull)
        assertEquals(30_000L, byId.getValue(f4).path("sentAmount").asLong())
        assertTrue(byId.getValue(f4).path("sentAt").asText().matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""")))

        // 장부 0 인 사람은 목록에 없고, 장부가 없는 사람의 목록은 비어 있다.
        val empty = user("E", M)
        val e = ok(ledgerList(empty))
        assertEquals(0L, e.path("receivableTotal").asLong())
        assertEquals(0, e.path("items").size())
    }

    @Test
    fun `S12b 보냈어요 받았어요 - 같은 금액 재전송은 200 무알림, 금액이 바뀌면 덮어쓰기, expectedAmount 불일치 705, 확정 뒤 포인트 원복`() {
        val a = user("민수", M)
        val b = user("지연", M)
        friends(a, b)
        val g1 = game(winner = a, loser = b, amount = 10_000L)
        passDeadline(g1)
        judgeNow(a)
        assertEquals(10_000L, friendBalance(a, b))

        // 받을 쪽(A)은 보낼 돈이 없다 — 700.
        unchanged("S12b 받을 쪽 보냈어요") { assertError(settleSent(a, b), ResponseCode.SNACKBAR_ERROR, "보낼 돈이 없어요") }
        // 줄 쪽(B)은 받을 돈이 없다 — 700.
        unchanged("S12b 줄 쪽 받았어요") { assertError(settleConfirm(b, a, 10_000L), ResponseCode.SNACKBAR_ERROR, "받을 돈이 없어요") }

        // §3 보냈어요 — 줄 돈 전액, 상대에게 SETTLEMENT_SENT(referenceId = 보낸 사람).
        val sent = ok(settleSent(b, a))
        assertEquals(setOf("balance", "sentAmount", "sentAt"), keys(sent))
        assertEquals(-10_000L, sent.path("balance").asLong())
        assertEquals(10_000L, sent.path("sentAmount").asLong())
        assertEquals(listOf("SETTLEMENT_SENT|$a|$b|지연님이 10,000원을 보냈대요. 확인해 주세요"), settlementNotifications())

        // 같은 금액 재전송 — 200, 기존 기록 그대로, 알림·DB 변화 없음(I4 와 같은 스냅샷 대조).
        val again = unchanged("S12b 같은 금액 재전송") { ok(settleSent(b, a)) }
        assertEquals(sent.path("sentAt").asText(), again.path("sentAt").asText())

        // 금액이 바뀜 — A 가 한 판 더 이긴다(+3,000 → 13,000). L9: A 의 확정 금액은 보냈어요 10,000, 3,000 은 남는다.
        val g2 = game(winner = a, loser = b, amount = 3_000L)
        passDeadline(g2)
        judgeNow(a)
        val mid = ok(friendLedger(a, b))
        assertEquals(13_000L, mid.path("balance").asLong())
        assertEquals(10_000L, mid.path("sentAmount").asLong())
        assertEquals(10_000L, mid.path("confirmAmount").asLong())
        assertEquals(3_000L, mid.path("remainingAfterConfirm").asLong())
        assertEquals(points(a) - 10_000L, mid.path("pointsAfterConfirm").asLong())

        // expectedAmount 검사 — 없음·1 미만 700, 서버 금액과 다르면 705.
        unchanged("S12b expectedAmount 없음") { assertError(settleConfirmRaw(a, b, "{}"), ResponseCode.SNACKBAR_ERROR, MSG_EXPECTED_INVALID) }
        unchanged("S12b 본문 없음") { assertError(raw(post("/api/v1/friends/$b/settlement/confirm"), a), ResponseCode.SNACKBAR_ERROR, MSG_EXPECTED_INVALID) }
        unchanged("S12b expectedAmount 0") { assertError(settleConfirm(a, b, 0L), ResponseCode.SNACKBAR_ERROR, MSG_EXPECTED_INVALID) }
        unchanged("S12b expectedAmount 불일치(전액)") { assertError(settleConfirm(a, b, 13_000L), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_AMOUNT_CHANGED) }

        // B 가 늘어난 금액까지 다시 보냈어요 → 덮어쓰기 + 재알림. 미확정 행은 여전히 1건.
        val resent = ok(settleSent(b, a))
        assertEquals(13_000L, resent.path("sentAmount").asLong())
        assertEquals(2, settlementNotifications().size)
        assertEquals(listOf("$b>$a|13000|open"), settlementRows())
        assertEquals(13_000L, ok(friendLedger(a, b)).path("confirmAmount").asLong())
        unchanged("S12b 덮어쓰기 뒤 옛 금액") { assertError(settleConfirm(a, b, 10_000L), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_AMOUNT_CHANGED) }

        // §4 받았어요 — 확정 뒤 상태, SETTLE 두 줄, 양쪽 포인트 원복(L10), 상대에게 SETTLEMENT_CONFIRMED.
        assertEquals(M + 13_000L, points(a))
        assertEquals(M - 13_000L, points(b))
        val conf = ok(settleConfirm(a, b, 13_000L))
        assertEquals(setOf("settledAmount", "balance", "sentAmount", "sentAt", "confirmAmount", "pointsAfterConfirm"), keys(conf))
        assertEquals(13_000L, conf.path("settledAmount").asLong())
        assertEquals(0L, conf.path("balance").asLong())
        assertTrue(conf.path("sentAmount").isNull && conf.path("sentAt").isNull && conf.path("confirmAmount").isNull && conf.path("pointsAfterConfirm").isNull)
        assertEquals(M, points(a), "L10 받은 사람 −m")
        assertEquals(M, points(b), "L10 준 사람 +m")
        assertEquals(listOf("SETTLE|$a|$b|-13000", "SETTLE|$b|$a|13000"), ledgerRows("SETTLE"))
        assertEquals(listOf("$b>$a|13000|confirmed|sent"), settlementRows())
        assertEquals("SETTLEMENT_CONFIRMED|$b|$a|민수님이 13,000원을 받았어요", settlementNotifications().last())
        unchanged("S12b 확정 뒤 재확정") { assertError(settleConfirm(a, b, 13_000L), ResponseCode.SNACKBAR_ERROR, "받을 돈이 없어요") }
        assertEquals(0, ok(ledgerList(a)).path("items").size(), "0 인 쌍은 목록에 없다")

        // §2 친구별 장부 — 빈 장부여도 200, 내역은 커서로 끝까지(size=1), 행의 합 = balance, 한 판 = 한 줄.
        assertFriendLedgerPaging(a, b, size = 1)
        val page = ok(friendLedger(a, b))
        assertEquals(0L, page.path("balance").asLong())
        assertEquals(
            setOf("friend", "balance", "sentAmount", "sentAt", "confirmAmount", "remainingAfterConfirm", "pointsAfterConfirm", "entries", "nextLedgerEntryId", "isPageEnd"),
            keys(page),
        )
        val entries = page.path("entries")
        assertEquals(listOf("SETTLE", "CHALLENGE", "CHALLENGE"), entries.map { it.path("type").asText() })
        assertTrue(entries[0].has("challenge") && entries[0].path("challenge").isNull, "SETTLE 은 challenge null")
        val ch = entries[1].path("challenge")
        assertEquals(setOf("challengeId", "title", "challengeDate", "betPoint", "myOutcome"), keys(ch))
        assertEquals(g2, ch.path("challengeId").asLong())
        assertEquals("운동", ch.path("title").asText(), "title = 내 미션 그대로")
        assertEquals(3_000L, ch.path("betPoint").asLong())
        assertEquals("WIN", ch.path("myOutcome").asText())
        assertEquals("LOSE", ok(friendLedger(b, a)).path("entries")[1].path("challenge").path("myOutcome").asText())

        // 에러 — 나 자신 / 없는 사용자 / 숫자 아님 → 700 `상대를 찾을 수 없어요`. size 범위 밖 → 700.
        unchanged("S12b 친구별 장부 에러") {
            assertError(friendLedger(a, a), ResponseCode.SNACKBAR_ERROR, MSG_NO_COUNTERPARTY)
            assertError(friendLedger(a, 9_999_999L), ResponseCode.SNACKBAR_ERROR, MSG_NO_COUNTERPARTY)
            assertError(raw(get("/api/v1/friends/x/ledger"), a), ResponseCode.SNACKBAR_ERROR, MSG_NO_COUNTERPARTY)
            assertError(friendLedger(a, b, "size=0"), ResponseCode.SNACKBAR_ERROR, "한 번에 받을 개수가 올바르지 않아요")
            assertError(friendLedger(a, b, "size=51"), ResponseCode.SNACKBAR_ERROR, "한 번에 받을 개수가 올바르지 않아요")
            assertError(settleSent(a, a), ResponseCode.SNACKBAR_ERROR, MSG_NO_COUNTERPARTY)
        }
        // 장부가 한 번도 없는 상대 — 빈 장부 200.
        val stranger = user("남", M)
        val none = ok(friendLedger(a, stranger))
        assertEquals(0, none.path("entries").size())
        assertEquals(true, none.path("isPageEnd").asBoolean(false))
        assertTrue(none.path("nextLedgerEntryId").isNull)

        // 토큰 없음 → 401.
        assertEquals(401, mockMvc.perform(get("/api/v1/ledger")).andReturn().response.status)
    }

    /**
     * 장부 방향이 뒤집힌 낡은 "보냈어요"(point_settlements 미확정 유니크가 방향 무관) — `LedgerService` KDoc 의 두 처리:
     * - 받았어요: 방향이 맞지 않는 낡은 행은 지우고 "보냈어요 없이 확정" 행(sent_at NULL)을 쓴다 (쌍 A·B)
     * - 보냈어요: 쌍의 미확정 행을 지금 방향·금액으로 덮어쓴다(payer/receiver 갱신) (쌍 A·C)
     */
    @Test
    fun `S12c 방향 뒤집힘 - 낡은 보냈어요는 sentAmount 로 나가지 않고 받았어요는 정리, 보냈어요는 방향째 덮어쓴다`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        friends(a, b, c)

        // 쌍 A·B: B 가 줄 5,000 → B 보냈어요 → 판 결과로 A 가 줄 3,000 으로 뒤집힘.
        judgeAll(game(winner = a, loser = b, amount = 5_000L))
        ok(settleSent(b, a))
        val beforeFlip = ok(friendLedger(a, b)).path("confirmAmount").asLong()
        assertEquals(5_000L, beforeFlip)
        judgeAll(game(winner = b, loser = a, amount = 8_000L))
        assertEquals(-3_000L, friendBalance(a, b))

        val aView = ok(friendLedger(a, b))
        assertTrue(aView.path("sentAmount").isNull, "A 가 보낸 게 아니다 — 낡은 B 의 기록은 A 의 보냈어요가 아니다")
        val bView = ok(friendLedger(b, a))
        assertEquals(3_000L, bView.path("balance").asLong())
        assertTrue(bView.path("sentAmount").isNull, "B 자신의 낡은 보냈어요가 '상대가 보냈대요' 로 둔갑하지 않는다")
        assertEquals(3_000L, bView.path("confirmAmount").asLong())
        // 뒤집히기 전 금액으로 A 가 확정하려 하면 — A 는 이제 받을 돈이 없다(700, 앱은 재조회해 방향 안내).
        unchanged("S12c 뒤집힌 뒤 옛 확정") { assertError(settleConfirm(a, b, beforeFlip), ResponseCode.SNACKBAR_ERROR, "받을 돈이 없어요") }

        ok(settleConfirm(b, a, 3_000L))
        assertEquals(listOf("$a>$b|3000|confirmed|nosent"), settlementRows(a, b), "낡은 행은 지워지고 보냈어요 없는 확정 행만")
        assertEquals(0L, friendBalance(a, b))

        // 쌍 A·C: A 가 줄 4,000 → A 보냈어요 → 뒤집혀 C 가 줄 2,000 → C 보냈어요 = 같은 행을 방향째 덮어쓴다 + A 에게 재알림.
        judgeAll(game(winner = c, loser = a, amount = 4_000L))
        ok(settleSent(a, c))
        judgeAll(game(winner = a, loser = c, amount = 6_000L))
        assertEquals(2_000L, friendBalance(a, c))
        assertTrue(ok(friendLedger(a, c)).path("sentAmount").isNull, "A 의 낡은 보냈어요는 A 가 받을 쪽이 된 뒤 보이지 않는다")
        val before = settlementNotifications().size
        val cs = ok(settleSent(c, a))
        assertEquals(2_000L, cs.path("sentAmount").asLong())
        assertEquals(listOf("$c>$a|2000|open"), settlementRows(a, c), "같은 미확정 행이 payer/receiver 째 갱신된다(쌍당 1건)")
        assertEquals(before + 1, settlementNotifications().size)
        assertEquals(2_000L, ok(friendLedger(a, c)).path("sentAmount").asLong())
        ok(settleConfirm(a, c, 2_000L))
        assertEquals(listOf("$c>$a|2000|confirmed|sent"), settlementRows(a, c))
    }

    /**
     * 판 결과 정산(자정 배치 = `/dev/judge`)과 "받았어요" 를 **실제 병렬 HTTP** 로 같은 쌍에 동시에 — 3라운드.
     * 확정이 먼저면 200(5,000 확정 → 판 결과 7,000 이 새로 남는다), 판정이 먼저면 금액이 12,000 으로 바뀌어 705 다.
     * 어느 쪽이든 두 사용자 행 잠금(user_id 오름차순)으로 한쪽이 뒤로 밀려 장부·잔액이 둘 중 한 상태로만 끝난다(I1~I5 포함).
     */
    @Test
    fun `S12d 판 결과 정산과 받았어요가 병렬로 겹쳐도 둘 중 한 상태로만 끝난다`() {
        val outcomes = mutableListOf<Int>()
        repeat(3) { round ->
            val d = user("D$round", M)
            val e = user("E$round", M)
            friends(d, e)
            judgeAll(game(winner = d, loser = e, amount = 5_000L))
            val g2 = game(winner = d, loser = e, amount = 7_000L)
            passDeadline(g2)
            assertEquals(5_000L, ok(friendLedger(d, e)).path("confirmAmount").asLong())

            val results = parallelAs(
                listOf(
                    Triple(e, "POST", "/api/v1/dev/judge" to "{}"),
                    Triple(d, "POST", "/api/v1/friends/$e/settlement/confirm" to """{"expectedAmount":5000}"""),
                ),
            )
            assertEquals(1, ok(results[0]).path("judged").asInt(), "round $round: ${results[0]}")
            val confirm = results[1]
            outcomes += confirm.path("code").asInt()
            when (confirm.path("code").asInt()) {
                ResponseCode.SUCCESS -> {
                    assertEquals(5_000L, confirm.path("data").path("settledAmount").asLong())
                    assertEquals(7_000L, friendBalance(d, e), "round $round — 확정 먼저: 판 결과 7,000 만 남는다")
                    assertEquals(M + 7_000L, points(d))
                    assertEquals(listOf("SETTLE|$d|$e|-5000", "SETTLE|$e|$d|5000"), ledgerRows("SETTLE", d, e))
                }
                ResponseCode.ONE_BUTTON_DIALOG_ERROR -> {
                    assertEquals(MSG_AMOUNT_CHANGED, confirm.path("message").asText())
                    assertEquals(12_000L, friendBalance(d, e), "round $round — 판정 먼저: 확정 없음")
                    assertEquals(M + 12_000L, points(d))
                    assertEquals(emptyList<String>(), ledgerRows("SETTLE", d, e))
                }
                else -> error("round $round: 예상 밖 응답 $confirm")
            }
            assertEquals("COMPLETED", status(g2))
        }
        LoggerFactory.getLogger(PointLifecycleE2ETest::class.java).info("S12d 병렬 결과(라운드별 확정 code): {}", outcomes)
    }

    /**
     * S12d 의 두 갈래를 **순서를 고정해** 둘 다 실제로 밟는다. 테스트 연결이 D 의 사용자 행을 먼저 잠가 두고(판정·확정이 모두
     * 이 행에서 멈춘다), 첫 요청이 잠금 대기에 들어간 것을 `pg_stat_activity` 로 확인한 뒤 둘째 요청을 보낸다. 잠금을 풀면
     * Postgres 가 대기 순서대로 넘겨준다 —
     * - 판정 먼저: 판정이 챌린지 행 → 사용자 행(오름차순)을 잡고 끝난 뒤 확정이 커밋된 원장(12,000)을 읽어 705
     * - 확정 먼저: 5,000 확정(200) 뒤 판정이 7,000 을 더한다
     * 두 요청 모두 같은 사용자 행에서 기다렸다는 것(대기 2건)이 "잠그고 읽는다"(계약 §4 동시성)의 직접 증거다.
     */
    @Test
    fun `S12e 경합 순서 고정 - 판정이 먼저 잡으면 확정은 기다렸다 705, 확정이 먼저면 200 뒤 판정`() {
        listOf(true, false).forEach { judgeFirst ->
            val d = user("D$judgeFirst", M)
            val e = user("E$judgeFirst", M)
            friends(d, e)
            judgeAll(game(winner = d, loser = e, amount = 5_000L))
            val g2 = game(winner = d, loser = e, amount = 7_000L)
            passDeadline(g2)

            val blocker = jdbc.dataSource!!.connection
            val pool = Executors.newFixedThreadPool(2)
            try {
                blocker.autoCommit = false
                blocker.prepareStatement("SELECT id FROM users WHERE id = ? FOR NO KEY UPDATE").use { st ->
                    st.setLong(1, minOf(d, e))
                    st.executeQuery().close()
                }
                val judge = { httpAs(e, "POST", "/api/v1/dev/judge", "{}") }
                val confirm = { httpAs(d, "POST", "/api/v1/friends/$e/settlement/confirm", """{"expectedAmount":5000}""") }
                val firstReq = if (judgeFirst) judge else confirm
                val secondReq = if (judgeFirst) confirm else judge

                val first = pool.submit<JsonNode>(firstReq)
                awaitLockWaiters(1)
                val second = pool.submit<JsonNode>(secondReq)
                awaitLockWaiters(2)
                blocker.rollback()

                val judged = (if (judgeFirst) first else second).get(30, TimeUnit.SECONDS)
                val confirmed = (if (judgeFirst) second else first).get(30, TimeUnit.SECONDS)
                assertEquals(1, ok(judged).path("judged").asInt(), judged.toString())
                if (judgeFirst) {
                    assertError(confirmed, ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_AMOUNT_CHANGED)
                    assertEquals(12_000L, friendBalance(d, e))
                    assertEquals(M + 12_000L, points(d))
                    assertEquals(emptyList<String>(), ledgerRows("SETTLE", d, e))
                } else {
                    assertEquals(5_000L, ok(confirmed).path("settledAmount").asLong())
                    assertEquals(7_000L, friendBalance(d, e))
                    assertEquals(M + 7_000L, points(d))
                    assertEquals(listOf("SETTLE|$d|$e|-5000", "SETTLE|$e|$d|5000"), ledgerRows("SETTLE", d, e))
                }
            } finally {
                pool.shutdownNow()
                if (!blocker.isClosed) {
                    runCatching { blocker.rollback() }
                    blocker.close()
                }
            }
        }
    }

    // ═══ S13 탈퇴 차단 3경로 (point-ledger L11~L13, 계약 §5) ════════════════

    @Test
    fun `S13 탈퇴 - 줄 돈 705, 진행 포인트 판 705, 받을 돈 미포기 705, 포기하면 FORFEIT 후 탈퇴 텍스트 판은 막지 않는다`() {
        val a = user("A", M)
        val b = user("B", M)
        val c = user("C", M)
        friends(a, b, c)

        // 시드: A 가 B 에게 진 판(줄 돈 6,000), A 가 C 에게 이긴 판(받을 돈 4,000), 진행 중 포인트 판, 진행 중 텍스트 판.
        judgeAll(game(winner = b, loser = a, amount = 6_000L), game(winner = a, loser = c, amount = 4_000L))
        val active = createPoint(a, listOf(c), 1_000L).also { ok(accept(c, it)) }
        val text = ok(create(a, listOf(b), """"betType":"TEXT","betContent":"치킨","betPoint":null""")).path("challengeId").asLong()
        ok(accept(b, text))
        assertEquals("IN_PROGRESS", status(text))

        // 둘 다 — blockers 두 개, DELETE 는 줄 돈 문구가 먼저(§5.2 순서).
        val both = ok(withdrawalCheck(a))
        assertEquals(
            setOf("canWithdraw", "blockers", "payables", "activePointChallenges", "receivables", "receivableTotal"),
            keys(both),
        )
        assertEquals(listOf("PAYABLE", "POINT_GAME_IN_PROGRESS"), both.path("blockers").map { it.asText() })
        assertEquals(setOf("friend", "amount"), keys(both.path("payables").first()))
        assertEquals(setOf("challengeId", "title", "status"), keys(both.path("activePointChallenges").first()))
        assertEquals(listOf("$active|운동|IN_PROGRESS"), both.path("activePointChallenges").map {
            "${it.path("challengeId").asLong()}|${it.path("title").asText()}|${it.path("status").asText()}"
        }, "텍스트 판은 차단 대상이 아니다")
        unchanged("S13 줄 돈 + 진행 판") { assertError(withdraw(a, true), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_WD_PAYABLE) }

        // 줄 돈 정산 → 진행 포인트 판만 남는다(L13).
        ok(settleSent(a, b))
        ok(settleConfirm(b, a, 6_000L))
        assertEquals(listOf("POINT_GAME_IN_PROGRESS"), ok(withdrawalCheck(a)).path("blockers").map { it.asText() })
        unchanged("S13 진행 포인트 판") { assertError(withdraw(a, true), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_WD_POINT_GAME) }

        // 판이 끝나면(A 인증·C 미인증 → A 승) 받을 돈만 남는다(L12) — 포기하지 않으면 705.
        verify(a, active)
        judgeAll(active)
        assertEquals(5_000L, friendBalance(a, c))
        val onlyRecv = ok(withdrawalCheck(a))
        assertEquals(true, onlyRecv.path("canWithdraw").asBoolean(false))
        assertEquals(5_000L, onlyRecv.path("receivableTotal").asLong())
        unchanged("S13 받을 돈 미포기") { assertError(withdraw(a, null), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_WD_RECEIVABLE) }
        Mockito.verifyNoInteractions(kakaoUnlinkPort)

        // 포기 → FORFEIT 두 줄 후 탈퇴. 진행 중 텍스트 판은 그대로(O2·O3).
        val cBefore = points(c)
        ok(withdraw(a, true))
        assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String::class.java, a))
        assertEquals(listOf("FORFEIT|$a|$c|-5000", "FORFEIT|$c|$a|5000"), forfeits())
        assertEquals(cBefore + 5_000L, points(c), "상대 빚이 지워지고 포인트도 원래대로")
        assertEquals(0L, friendBalance(c, a))
        assertEquals("IN_PROGRESS", status(text))
        // 상대 화면 — 목록에서 사라지고, 친구별 장부에는 FORFEIT 행(challenge null)이 남는다. 탈퇴자 닉네임은 익명화 값.
        assertEquals(0, ok(ledgerList(c)).path("items").size())
        val cView = ok(friendLedger(c, a))
        assertEquals("탈퇴한 사용자", cView.path("friend").path("nickname").asText())
        assertEquals("FORFEIT", cView.path("entries").first().path("type").asText())
        assertEquals(5_000L, cView.path("entries").first().path("amount").asLong())
        assertTrue(cView.path("entries").first().path("challenge").isNull)
    }

    // ═══ S14 그룹 포인트 판의 친구 조건 (point-ledger L14, 계약 §7) ══════════

    @Test
    fun `S14 L14 - POINT 3명 이상은 초대자끼리도 친구여야 하고 bet-eligibility 가 nonFriendPairs 로 미리 알린다`() {
        val a = user("A", M)
        val minsu = user("민수", M)
        val jiyeon = user("지연", M)
        val soyoung = user("소영", 9_999L)
        // A 는 셋 모두와 친구. 민수–지연·민수–소영은 친구, 지연–소영은 친구가 아니다.
        friends(a, minsu); friends(a, jiyeon); friends(a, soyoung)
        friends(minsu, jiyeon); friends(minsu, soyoung)

        // 조회 — 요청 userIds 안의 쌍만, 초대 순(A 가 먼저 초대된 쪽), 객체 원소. 2명 미만이면 [].
        unchanged("S14 조회") {
            val d = ok(eligibility(a, "betPoint=10000&userIds=$minsu,$jiyeon,$soyoung"))
            assertEquals(listOf("$jiyeon|$soyoung"), d.path("nonFriendPairs").map { "${it.path("userIdA").asLong()}|${it.path("userIdB").asLong()}" })
            assertEquals(setOf("userIdA", "userIdB"), keys(d.path("nonFriendPairs").first()))
            val reversed = ok(eligibility(a, "betPoint=10000&userIds=$soyoung,$minsu,$jiyeon"))
            assertEquals(listOf("$soyoung|$jiyeon"), reversed.path("nonFriendPairs").map { "${it.path("userIdA").asLong()}|${it.path("userIdB").asLong()}" })
            assertEquals(0, ok(eligibility(a, "betPoint=10000&userIds=$jiyeon")).path("nonFriendPairs").size())
            assertEquals(0, ok(eligibility(a, "betPoint=10000&userIds=$minsu,$jiyeon")).path("nonFriendPairs").size())
        }

        // 생성 — 700 첫 쌍 이름, 아무것도 생기지 않는다. 초대자 잔액 부족(소영 9,999)보다 먼저다.
        unchanged("S14 생성 L14") {
            assertError(
                create(a, listOf(minsu, jiyeon, soyoung), pointBet(10_000L)),
                ResponseCode.SNACKBAR_ERROR, "지연·소영님은 서로 친구가 아니어서 포인트 내기를 함께할 수 없어요",
            )
        }
        assertEquals(0, count("SELECT COUNT(*) FROM challenges"))
        // 텍스트 판은 G8 그대로(신청자와만 친구면 된다), 1:1 포인트 판도 L14 대상이 아니다.
        assertEquals(ResponseCode.SUCCESS, create(a, listOf(jiyeon, soyoung), """"betType":"TEXT","betContent":"치킨","betPoint":null""").path("code").asInt())
        createPoint(a, listOf(jiyeon), 10_000L)
        // 모두 서로 친구인 조합은 통과한다.
        createPoint(a, listOf(minsu, jiyeon), 10_000L)
        assertEquals(M - 20_000L, points(a))
    }

    // ═══ S15 받았어요로 잔액 음수 (point-ledger L19) ══════════════════════

    /**
     * spec L19 예시 그대로 — 받을 30,000 · 다른 친구에게 줄 100,000 · 진행 판에 묶인 20,000 → 잔액 10,000 에서 받았어요 30,000
     * 확정 → −20,000. 음수인 동안 포인트 판 신청 700 · 받은 도전장 수락 705 · `canBet` false, 텍스트 판은 가능.
     * 진행 판이 끝나면(진 판 5,000 · 이긴 판 15,000) **판정이 실패하지 않고** 회복한다: 진 판 뒤 −20,000(판정 전보다 낮아지지
     * 않음), 이긴 판 뒤 +10,000 = L3 `100,000 + Σ장부(−100,000 −5,000 +15,000) − 묶임 0`.
     * 준비는 전부 API(가입 잔액 100,000 = L2 만 [user] 로).
     */
    @Test
    fun `S15 L19 - 받았어요로 잔액이 음수가 되어도 확정되고, 음수인 동안 포인트 판은 막히고 텍스트는 되며, 진행 판 종료 판정이 성공해 회복한다`() {
        val a = user("A", 100_000L)
        val b = user("B", M)
        val c = user("C", M)
        val d = user("D", M)
        val e = user("E", M)
        val f = user("F", M)
        friends(a, b, c, d, e, f)

        // 받을 30,000(C) → 줄 100,000(D).
        judgeAll(game(winner = a, loser = c, amount = 30_000L))
        judgeAll(game(winner = d, loser = a, amount = 100_000L))
        assertEquals(30_000L, friendBalance(a, c))
        assertEquals(-100_000L, friendBalance(a, d))
        assertEquals(30_000L, points(a))
        // 진행 판 묶임 20,000 — E 와 5,000(질 판), F 와 15,000(이길 판).
        val lose = createPoint(a, listOf(e), 5_000L).also { ok(accept(e, it)) }
        val win = createPoint(a, listOf(f), 15_000L).also { ok(accept(f, it)) }
        assertEquals(listOf("IN_PROGRESS", "IN_PROGRESS"), listOf(status(lose), status(win)))
        // 음수가 되기 전에 받은 포인트 도전장(B → A 1,000) — 음수가 된 뒤 수락을 본다.
        val pending = createPoint(b, listOf(a), 1_000L)
        assertEquals(10_000L, points(a), "spec 예시 — 잔액 10,000")

        // 확정 전 미리 보기 — pointsAfterConfirm = 10,000 − 30,000(서버 계산, 음수 그대로).
        val item = ok(ledgerList(a)).path("items").single { it.path("friend").path("userId").asLong() == c }
        assertEquals(30_000L, item.path("confirmAmount").asLong())
        assertEquals(-20_000L, item.path("pointsAfterConfirm").asLong())
        assertEquals(-20_000L, ok(friendLedger(a, c)).path("pointsAfterConfirm").asLong())
        val dItem = ok(ledgerList(a)).path("items").single { it.path("friend").path("userId").asLong() == d }
        assertTrue(dItem.path("pointsAfterConfirm").isNull, "줄 쪽은 null")

        // 받았어요 — 확정된다(L19). 받은 사람 −30,000 → −20,000, 준 사람 +30,000.
        val cBefore = points(c)
        val conf = ok(settleConfirm(a, c, 30_000L))
        assertEquals(30_000L, conf.path("settledAmount").asLong())
        assertEquals(0L, conf.path("balance").asLong())
        assertTrue(conf.path("confirmAmount").isNull && conf.path("pointsAfterConfirm").isNull)
        assertEquals(-20_000L, points(a))
        assertEquals(-20_000L, getJson(a, "/api/v1/users/me").path("points").asLong(), "/users/me points 는 음수가 될 수 있다")
        assertEquals(cBefore + 30_000L, points(c))
        assertEquals(listOf("SETTLE|$a|$c|-30000", "SETTLE|$c|$a|30000"), ledgerRows("SETTLE"))
        assertEquals(listOf("$c>$a|30000|confirmed|nosent"), settlementRows())

        // 음수인 동안 — 새 포인트 판 금지(기존 잔액 부족과 같은 경로·문구), 텍스트 판은 된다.
        unchanged("S15 음수 신청") { assertError(create(a, listOf(b), pointBet(1L)), ResponseCode.SNACKBAR_ERROR, MSG_INSUFFICIENT) }
        unchanged("S15 음수 수락") { assertError(accept(a, pending), ResponseCode.ONE_BUTTON_DIALOG_ERROR, MSG_INSUFFICIENT) }
        unchanged("S15 음수 canBet") {
            assertEquals(listOf(false), ok(eligibility(b, "betPoint=1&userIds=$a")).path("items").map { it.path("canBet").asBoolean() })
        }
        unchanged("S15 음수인 사람에게 신청") {
            assertEquals(ResponseCode.SNACKBAR_ERROR, create(b, listOf(a), pointBet(1L)).path("code").asInt())
        }
        ok(create(a, listOf(b), """"betType":"TEXT","betContent":"치킨","betPoint":null"""))
        val textIn = ok(create(b, listOf(a), """"betType":"TEXT","betContent":"피자","betPoint":null""")).path("challengeId").asLong()
        ok(accept(a, textIn))
        assertEquals(-20_000L, points(a), "텍스트 판은 잔액과 무관")

        // 진 판 종료 — 판정 전 −20,000 인 낸 사람. 판정이 성공하고, 흐름 먼저·해제 나중(0 을 가로지르는 TRANSFER 행 없음).
        verify(e, lose)
        judgeAll(lose)
        assertEquals("COMPLETED", status(lose))
        assertEquals(listOf("$a→$e:5000"), transfers(lose))
        assertEquals(
            listOf("BET_LOCK", "BET_TRANSFER", "BET_RELEASE"),
            strings("SELECT reason FROM point_ledger WHERE challenge_id = $lose AND user_id = $a ORDER BY id"),
            "B < 0 — 해제가 흐름 뒤",
        )
        assertEquals(-20_000L, points(a), "판 종료로 판정 전보다 낮아지지 않는다(낸 사람 순변화 0)")
        assertEquals(mapOf(a to 0L, e to 10_000L), payouts(lose))

        // 이긴 판 종료 — 음수인 받는 사람도 판정 성공, 잔액 회복.
        verify(a, win)
        judgeAll(win)
        assertEquals(listOf("$f→$a:15000"), transfers(win))
        assertEquals(mapOf(a to 30_000L, f to 0L), payouts(win))
        assertEquals(10_000L, points(a), "L3 — 100,000 + (−100,000 −5,000 +15,000) − 묶임 0")
        assertEquals(-5_000L, friendBalance(a, e))
        assertEquals(15_000L, friendBalance(a, f))

        // 회복 — 다시 걸 수 있다. 음수일 때 705 였던 받은 도전장을 이제 수락한다.
        assertEquals(listOf(true), ok(eligibility(b, "betPoint=1000&userIds=$a")).path("items").map { it.path("canBet").asBoolean() })
        ok(accept(a, pending))
        assertEquals(9_000L, points(a))
        assertEquals(emptyList<String>(), i1Violations(), "I1 — SETTLE 만 0 이상→음수")
        assertEquals(
            1,
            count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ? AND reason = 'SETTLE' AND amount < 0", a),
            "0 이상→음수를 만든 행은 이 SETTLE 하나",
        )
    }

    // ═══ 불변식 ═════════════════════════════════════════════════════════

    /**
     * I1(point-ledger L19 재정의) — 사용자마다 원장을 누적하며
     *  ① 모든 `BET_LOCK` 직후 잔액 ≥ 0 (걸 때는 언제나 잔액 ≥ 건 금액)
     *  ② 잔액이 **0 이상에서 음수로** 내려가는 행은 `SETTLE`(받는 쪽 −m)뿐 — 판 종료 `BET_TRANSFER`·`FORFEIT` 등은 그러지 않는다.
     * 누적 순서는 원장 id 순, 단 지급 행(SIGNUP/MIGRATION_GRANT)을 맨 앞에 둔다 — 준비 [setBalance] 가 지급 행을 지우고
     * 다시 넣어 id 가 뒤로 가지만 뜻은 "시작 잔액" 이다(실서비스에서 지급은 언제나 첫 행).
     *
     * I2 — 잔액 = Σ원장. 잔액이 음수인 것 자체는 위반이 아니다(L19).
     */
    private fun assertI1I2() {
        jdbc.queryForList(
            "SELECT u.id, u.points, COALESCE((SELECT SUM(l.amount) FROM point_ledger l WHERE l.user_id = u.id), 0) AS total FROM users u",
        ).forEach {
            val p = (it["points"] as Number).toLong()
            assertEquals(p, (it["total"] as Number).toLong(), "I2 — 사용자 ${it["id"]} points = Σ원장")
        }
        assertEquals(emptyList<String>(), i1Violations(), "I1 — BET_LOCK 뒤 음수 / SETTLE 아닌 행이 0 이상→음수")
    }

    /** [assertI1I2] ①② 위반 행 설명(빈 목록 = 통과). */
    private fun i1Violations(): List<String> {
        val rows = jdbc.query(
            "SELECT id, user_id, reason, amount FROM point_ledger " +
                "ORDER BY user_id, CASE WHEN reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT') THEN 0 ELSE 1 END, id",
        ) { rs, _ -> listOf(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4)) }
        return rows.groupBy { it[1] as Long }.flatMap { (userId, list) ->
            var running = 0L
            list.mapNotNull { (id, _, reason, amount) ->
                val prev = running
                running += amount as Long
                when {
                    reason == "BET_LOCK" && running < 0 -> "사용자 $userId 원장 $id BET_LOCK 뒤 음수 ($prev→$running)"
                    prev >= 0 && running < 0 && reason != "SETTLE" -> "사용자 $userId 원장 $id $reason 가 0 이상→음수 ($prev→$running)"
                    else -> null
                }
            }
        }
    }

    /**
     * I3 — 판마다 원장이 판 상태와 맞는다 (point-ledger 불변식 1 포함). `locked = −ΣBET_LOCK`.
     * - 진행·대기(PENDING/IN_PROGRESS): 묶인 잔여 `locked − REFUND − RELEASE` = SIGNED 수 × betPoint, 환불·해제·흐름 0
     * - 시작 전 종료(REJECTED/EXPIRED/삭제): `locked = ΣREFUND`, 해제·흐름 0
     * - COMPLETED: **불변식 1** — `ΣBET_LOCK + ΣBET_RELEASE = 0`(locked = RELEASE), `ΣBET_TRANSFER = 0`, 환불 0.
     *   사람마다 `participants.payout = 내 RELEASE + 내 TRANSFER`(계약 §6).
     * - 레거시 `BET_PAYOUT` 은 새로 생기지 않는다(소멸·지급 규칙 폐기).
     */
    private fun assertI3() {
        val rows = jdbc.queryForList(
            """
            SELECT l.challenge_id AS cid,
                   -COALESCE(SUM(l.amount) FILTER (WHERE l.reason = 'BET_LOCK'), 0)    AS locked,
                   COALESCE(SUM(l.amount) FILTER (WHERE l.reason = 'BET_REFUND'), 0)   AS refunded,
                   COALESCE(SUM(l.amount) FILTER (WHERE l.reason = 'BET_RELEASE'), 0)  AS released,
                   COALESCE(SUM(l.amount) FILTER (WHERE l.reason = 'BET_TRANSFER'), 0) AS transfer_sum,
                   COUNT(*) FILTER (WHERE l.reason = 'BET_TRANSFER')                   AS transfer_rows,
                   c.status, c.bet_point,
                   (SELECT COUNT(*) FROM challenge_participants p WHERE p.challenge_id = l.challenge_id AND p.signed_at IS NOT NULL) AS signed
              FROM point_ledger l LEFT JOIN challenges c ON c.id = l.challenge_id
             WHERE l.challenge_id IS NOT NULL
             GROUP BY l.challenge_id, c.status, c.bet_point
            """.trimIndent(),
        )
        rows.forEach {
            val cid = it["cid"]
            val locked = (it["locked"] as Number).toLong()
            val refunded = (it["refunded"] as Number).toLong()
            val released = (it["released"] as Number).toLong()
            val transferSum = (it["transfer_sum"] as Number).toLong()
            val transferRows = (it["transfer_rows"] as Number).toLong()
            val held = locked - refunded - released
            val label = "챌린지 $cid(${it["status"] ?: "삭제"}): lock=$locked refund=$refunded release=$released transfer=$transferSum/$transferRows"
            when (it["status"] as String?) {
                "PENDING", "IN_PROGRESS" -> {
                    val expectedHeld = (it["signed"] as Number).toLong() * (it["bet_point"] as Number).toLong()
                    assertEquals(expectedHeld, held, "I3 — $label 묶인 금액 = 서명자 × betPoint")
                    assertEquals(0L, refunded + released + transferRows, "I3 — $label 아직 환불·해제·흐름이 없다")
                }
                null, "REJECTED", "EXPIRED" -> {
                    assertEquals(locked, refunded, "I3 — $label 시작 전 종료 = 전원 환불")
                    assertEquals(0L, released + transferRows, "I3 — $label 정산 행 없음")
                }
                "COMPLETED" -> {
                    assertEquals(0L, -locked + released, "I3·불변식 1 — $label Σ LOCK + Σ RELEASE = 0")
                    assertEquals(0L, transferSum, "I3·불변식 1 — $label Σ TRANSFER = 0")
                    assertEquals(0L, refunded, "I3 — $label 종료 판은 환불이 아니라 해제")
                }
                else -> error("알 수 없는 상태 ${it["status"]} (챌린지 $cid)")
            }
        }
        // 계약 §6 — 정산된 판의 서명자 payout = 내 RELEASE + 내 TRANSFER.
        assertEquals(
            emptyList<String>(),
            strings(
                """
                SELECT p.challenge_id || '|' || p.user_id || '|' || COALESCE(p.payout::text, 'null') || '<>' ||
                       COALESCE((SELECT SUM(l.amount) FROM point_ledger l WHERE l.challenge_id = p.challenge_id AND l.user_id = p.user_id
                                  AND l.reason IN ('BET_RELEASE', 'BET_TRANSFER')), 0)
                  FROM challenge_participants p JOIN challenges c ON c.id = p.challenge_id
                 WHERE c.status = 'COMPLETED' AND c.bet_type = 'POINT' AND p.signed_at IS NOT NULL
                   AND p.payout IS DISTINCT FROM COALESCE((SELECT SUM(l.amount) FROM point_ledger l WHERE l.challenge_id = p.challenge_id
                                  AND l.user_id = p.user_id AND l.reason IN ('BET_RELEASE', 'BET_TRANSFER')), 0)
                """.trimIndent(),
            ),
            "I3 — payout = RELEASE + TRANSFER",
        )
        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE reason = 'BET_PAYOUT'"), "I3 — 레거시 BET_PAYOUT 은 더 쓰지 않는다")
        // 원장이 없는 POINT 챌린지는 없어야 한다(신청자는 생성 시 반드시 BET_LOCK).
        assertEquals(
            0,
            count("SELECT COUNT(*) FROM challenges c WHERE c.bet_type = 'POINT' AND NOT EXISTS (SELECT 1 FROM point_ledger l WHERE l.challenge_id = c.id AND l.reason = 'BET_LOCK')"),
            "I3 — BET_LOCK 없는 POINT 챌린지",
        )
        // 환불·해제는 그 사람의 BET_LOCK 과 같은 금액으로만.
        assertEquals(
            0,
            count(
                "SELECT COUNT(*) FROM point_ledger r WHERE r.reason IN ('BET_REFUND', 'BET_RELEASE') AND NOT EXISTS " +
                    "(SELECT 1 FROM point_ledger k WHERE k.reason = 'BET_LOCK' AND k.challenge_id = r.challenge_id AND k.user_id = r.user_id AND k.amount = -r.amount)",
            ),
            "I3 — 묶지 않은 사람·금액의 환불/해제",
        )
    }

    /**
     * I5 — 친구 장부 (point-ledger 불변식 2 + 뷰 L15).
     * - 상대방 행 전체 합 = 0
     * - 행마다 거울 행이 있다: 같은 판·사유, 사람·상대방이 뒤바뀌고 금액 부호가 반대(BET_TRANSFER 두 줄)
     * - 쌍마다 내 장부 = −상대 장부
     * - 뷰 `friend_point_balances` = 원장 상대방 행 합산
     */
    private fun assertI5() {
        assertEquals(0L, jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM point_ledger WHERE counterparty_user_id IS NOT NULL", Long::class.java), "I5 — 상대방 행 합 0")
        assertEquals(
            0,
            count(
                "SELECT COUNT(*) FROM point_ledger x WHERE x.reason = 'BET_TRANSFER' AND NOT EXISTS (SELECT 1 FROM point_ledger y " +
                    "WHERE y.reason = 'BET_TRANSFER' AND y.challenge_id = x.challenge_id AND y.user_id = x.counterparty_user_id " +
                    "AND y.counterparty_user_id = x.user_id AND y.amount = -x.amount)",
            ),
            "I5 — BET_TRANSFER 거울 행",
        )
        assertEquals(
            0,
            count(
                "SELECT COUNT(*) FROM friend_point_balances b LEFT JOIN friend_point_balances r ON r.user_id = b.friend_id AND r.friend_id = b.user_id " +
                    "WHERE r.balance IS DISTINCT FROM -b.balance",
            ),
            "I5 — 쌍마다 내 장부 = −상대 장부",
        )
        val fromView = strings("SELECT user_id || '>' || friend_id || '=' || balance FROM friend_point_balances ORDER BY 1")
        val fromLedger = strings(
            "SELECT user_id || '>' || counterparty_user_id || '=' || SUM(amount) FROM point_ledger WHERE counterparty_user_id IS NOT NULL " +
                "GROUP BY user_id, counterparty_user_id ORDER BY 1",
        )
        assertEquals(fromLedger, fromView, "I5 — 뷰 = 원장 합산")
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
        "ledger" to strings(
            "SELECT id || '|' || user_id || '|' || COALESCE(challenge_id::text, '-') || '|' || reason || '|' || amount || '|' || " +
                "COALESCE(counterparty_user_id::text, '-') FROM point_ledger ORDER BY id",
        ),
        "challenges" to strings("SELECT id || '|' || status || '|' || deadline || '|' || COALESCE(completed_at::text, '-') FROM challenges ORDER BY id"),
        "participants" to strings(
            "SELECT challenge_id || '|' || user_id || '|' || COALESCE(signed_at::text, '-') || '|' || rejected || '|' || forfeited || '|' || " +
                "COALESCE(outcome, '-') || '|' || COALESCE(payout::text, '-') || '|' || COALESCE(mission, '-') || '|' || (signature_data IS NOT NULL) " +
                "FROM challenge_participants ORDER BY challenge_id, user_id",
        ),
        "contracts" to strings("SELECT challenge_id || '|' || md5(content) || '|' || is_finalized FROM contracts ORDER BY challenge_id"),
        "verifications" to strings("SELECT challenge_id || '|' || user_id || '|' || status FROM verifications ORDER BY challenge_id, user_id"),
        "notifications" to strings("SELECT COUNT(*)::text FROM notifications"),
        "settlements" to strings(
            "SELECT id || '|' || payer_id || '|' || receiver_id || '|' || amount || '|' || COALESCE(sent_at::text, '-') || '|' || " +
                "COALESCE(confirmed_at::text, '-') FROM point_settlements ORDER BY id",
        ),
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

    // ─── point-ledger API 헬퍼 ───────────────────────────────────────

    private fun ledgerList(by: Long): JsonNode = raw(get("/api/v1/ledger"), by)

    private fun friendLedger(by: Long, friendId: Long, query: String = ""): JsonNode =
        raw(get("/api/v1/friends/$friendId/ledger" + if (query.isEmpty()) "" else "?$query"), by)

    private fun settleSent(by: Long, friendId: Long): JsonNode = raw(post("/api/v1/friends/$friendId/settlement/sent"), by)

    private fun settleConfirm(by: Long, friendId: Long, expected: Long): JsonNode =
        settleConfirmRaw(by, friendId, """{"expectedAmount":$expected}""")

    private fun settleConfirmRaw(by: Long, friendId: Long, body: String): JsonNode =
        raw(post("/api/v1/friends/$friendId/settlement/confirm").contentType(MediaType.APPLICATION_JSON).content(body), by)

    private fun withdrawalCheck(by: Long): JsonNode = raw(get("/api/v1/users/me/withdrawal-check"), by)

    /** @param forfeit null 이면 파라미터 없이 */
    private fun withdraw(by: Long, forfeit: Boolean?): JsonNode =
        raw(delete("/api/v1/users/me" + (forfeit?.let { "?forfeitReceivables=$it" } ?: "")), by)

    /** [winner] 신청 → [loser] 수락 → [winner] 만 인증. 마감·판정은 호출부([judgeAll] 또는 passDeadline + judgeNow). */
    private fun game(winner: Long, loser: Long, amount: Long): Long {
        val id = createPoint(winner, listOf(loser), amount)
        ok(accept(loser, id))
        verify(winner, id)
        return id
    }

    private fun judgeAll(vararg ids: Long) {
        passDeadline(*ids)
        assertEquals(ids.size, judgeNow(ids.first().let { jdbc.queryForObject("SELECT user_id FROM challenge_participants WHERE challenge_id = ? LIMIT 1", Long::class.java, it)!! }).path("judged").asInt())
    }

    /** 친구별 장부를 [size] 씩 끝까지 — 불변식 isPageEnd == (next == null), id DESC, 행 합 = balance, 판마다 한 줄. */
    private fun assertFriendLedgerPaging(me: Long, friendId: Long, size: Int) {
        val ids = mutableListOf<Long>()
        var sum = 0L
        var cursor: Long? = null
        var balance: Long? = null
        val challengeIds = mutableListOf<Long>()
        do {
            val page = ok(friendLedger(me, friendId, "size=$size" + (cursor?.let { "&nextLedgerEntryId=$it" } ?: "")))
            balance = page.path("balance").asLong()
            val next = page.path("nextLedgerEntryId").takeUnless { it.isNull }?.asLong()
            assertEquals(next == null, page.path("isPageEnd").asBoolean(), "불변식 isPageEnd == (nextLedgerEntryId == null): $page")
            assertTrue(page.path("entries").size() <= size)
            page.path("entries").forEach {
                ids += it.path("ledgerEntryId").asLong()
                sum += it.path("amount").asLong()
                if (!it.path("challenge").isNull) challengeIds += it.path("challenge").path("challengeId").asLong()
            }
            cursor = next
        } while (cursor != null)
        assertEquals(ids.sortedDescending(), ids, "id DESC")
        assertEquals(ids.distinct(), ids, "페이지가 겹치지 않는다")
        assertEquals(balance, sum, "내역 행의 합 = balance")
        assertEquals(challengeIds.distinct(), challengeIds, "한 판 = 한 줄")
        assertEquals(
            count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ? AND counterparty_user_id = ?", me, friendId),
            ids.size,
        )
    }

    /** 서로 다른 사용자의 요청 여러 건을 실제 Tomcat 포트로 동시에 쏜다(래치로 출발을 맞춘다). 결과는 요청 순서. */
    private fun parallelAs(requests: List<Triple<Long, String, Pair<String, String>>>): List<JsonNode> {
        val client = HttpClient.newHttpClient()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(requests.size)
        try {
            val futures = requests.map { (userId, method, pathBody) ->
                val token = jwtTokenProvider.generateAccessToken(userId)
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

    /** 한 사용자로 실제 Tomcat 포트에 요청 1건(병렬 시나리오용). */
    private fun httpAs(userId: Long, method: String, path: String, body: String): JsonNode {
        val req = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Authorization", "Bearer ${jwtTokenProvider.generateAccessToken(userId)}")
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body))
            .build()
        return mapper.readTree(HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8)).body())
    }

    /** 이 DB 에서 잠금을 기다리는 세션이 [n] 개가 될 때까지(최대 10초). */
    private fun awaitLockWaiters(n: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            val waiting = count("SELECT COUNT(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")
            if (waiting >= n) return
            check(System.nanoTime() < deadline) { "잠금 대기 세션이 $n 개가 되지 않았다(현재 $waiting)" }
            Thread.sleep(20)
        }
    }

    private fun keys(node: JsonNode): Set<String> = node.fieldNames().asSequence().toSet()

    /** 정산 알림 — `type|수신자|referenceId|본문`, id 순. */
    private fun settlementNotifications(): List<String> = strings(
        "SELECT type || '|' || user_id || '|' || reference_id || '|' || body FROM notifications WHERE type LIKE 'SETTLEMENT_%' ORDER BY id",
    )

    /** 원장 행 `사유|사람|상대|금액`, [reason] 만. [among] 이 있으면 그 사람들 행만. */
    private fun ledgerRows(reason: String, vararg among: Long): List<String> = strings(
        "SELECT reason || '|' || user_id || '|' || counterparty_user_id || '|' || amount FROM point_ledger WHERE reason = '$reason'" +
            (if (among.isEmpty()) "" else " AND user_id IN (${among.joinToString(",")})") + " ORDER BY id",
    )

    private fun forfeits(): List<String> = ledgerRows("FORFEIT")

    /** point_settlements — `payer>receiver|amount|open|confirmed(sent|nosent)`, id 순. [pair] 가 있으면 그 쌍만. */
    private fun settlementRows(vararg pair: Long): List<String> = strings(
        "SELECT payer_id || '>' || receiver_id || '|' || amount || '|' || " +
            "CASE WHEN confirmed_at IS NULL THEN 'open' ELSE 'confirmed|' || CASE WHEN sent_at IS NULL THEN 'nosent' ELSE 'sent' END END " +
            "FROM point_settlements" +
            (if (pair.isEmpty()) "" else " WHERE payer_id IN (${pair.joinToString(",")}) AND receiver_id IN (${pair.joinToString(",")})") +
            " ORDER BY id",
    )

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

    /** 이 판의 쌍별 흐름 — 낸 사람 행(−x, 상대방 = 받는 사람) 기준 `낸 사람→받는 사람:x`, 원장 id 순(= 낸 사람 → 받는 사람 문서 순서). */
    private fun transfers(challengeId: Long): List<String> = jdbc.query(
        "SELECT user_id, counterparty_user_id, amount FROM point_ledger WHERE challenge_id = ? AND reason = 'BET_TRANSFER' AND amount < 0 ORDER BY id",
        { rs, _ -> "${rs.getLong(1)}→${rs.getLong(2)}:${-rs.getLong(3)}" },
        challengeId,
    )

    /** 뷰 `friend_point_balances`(V19) — [userId] 관점 [friendId] 와의 장부. 행이 없으면 0. */
    private fun friendBalance(userId: Long, friendId: Long): Long = jdbc.query(
        "SELECT balance FROM friend_point_balances WHERE user_id = ? AND friend_id = ?",
        { rs, _ -> rs.getLong(1) },
        userId, friendId,
    ).singleOrNull() ?: 0L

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

    /**
     * play.sh cmd_balance 와 같은 방식 — 지급 행 금액을 `목표 − Σ(지급 외 원장)` 으로 역산한다.
     * V19 이후 SETTLE·FORFEIT 도 challenge_id NULL 이라 지급 행은 사유로 고른다.
     */
    private fun setBalance(userId: Long, target: Long) {
        val bet = jdbc.queryForObject(
            "SELECT COALESCE(SUM(amount), 0) FROM point_ledger WHERE user_id = ? AND reason NOT IN ('SIGNUP_GRANT', 'MIGRATION_GRANT')", Long::class.java, userId,
        )!!
        val grant = target - bet
        require(grant >= 0) { "목표 $target 는 지급액이 음수가 된다" }
        jdbc.update("DELETE FROM point_ledger WHERE user_id = ? AND reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT')", userId)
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
