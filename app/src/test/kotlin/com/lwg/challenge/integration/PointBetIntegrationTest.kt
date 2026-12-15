package com.lwg.challenge.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lwg.challenge.core.auth.JwtTokenProvider
import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.oneOnOne
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.point.PointPolicy
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.infra.entity.auth.UserEntity
import com.lwg.challenge.infra.entity.friend.FriendshipEntity
import com.lwg.challenge.infra.jpa.auth.UserJpaRepository
import com.lwg.challenge.infra.jpa.friend.FriendshipJpaRepository
import com.lwg.challenge.service.challenge.ChallengeJudgementService
import com.lwg.challenge.service.point.PointService
import com.lwg.challenge.service.user.WithdrawalTransactionalWorker
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIf
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 포인트 배팅 왕복 — 실제 Postgres + Flyway V1~V19 + Spring 트랜잭션 프록시 (point-bet · point-ledger L4·L5).
 *
 * 🔴 서비스 단위 테스트는 fake 저장소라 다음을 증명하지 못한다 — 그래서 여기 있다:
 * - **롤백**: 생성 잔액 부족 시 이미 INSERT 된 챌린지·참가자 행이 사라지는가, 수락 705 에서 서명이 남지 않는가.
 * - **조건부 UPDATE 한 문장**: 같은 사람이 두 챌린지를 동시에 수락해도 잔액이 음수가 되지 않는가.
 * - **`MANDATORY`**: `PointService` 가 트랜잭션 밖 호출을 실제로 거부하는가(프록시에서만 동작).
 * - **DB 제약**: 원장 `UNIQUE`·`CHECK` 와 `users.points` 가 실제 스키마에서 맞물리는가.
 *
 * 모든 테스트 끝에 [assertLedgerInvariant] 가 *"사용자별 points = Σ원장, 음수 없음"* 을 확인한다(계약 §6 불변식).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@EnabledIf(
    value = "com.lwg.challenge.integration.PointBetIntegrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class PointBetIntegrationTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var userJpaRepository: UserJpaRepository
    @Autowired lateinit var friendshipJpaRepository: FriendshipJpaRepository
    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider
    @Autowired lateinit var jdbcTemplate: JdbcTemplate
    @Autowired lateinit var pointService: PointService
    @Autowired lateinit var judgementService: ChallengeJudgementService
    @Autowired lateinit var withdrawalWorker: WithdrawalTransactionalWorker
    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @LocalServerPort var port: Int = 0

    companion object {
        const val SIGNATURE = """{"v":1,"g":1000,"s":[[100,200,110,210]]}"""
        val SIGNATURE_FIELD = "\"" + SIGNATURE.replace("\"", "\\\"") + "\""
        /** 가입 지급(point-ledger L2 — 100,000). [newUser] 가 실제 가입 경로로 준다. */
        const val GRANT = PointPolicy.SIGNUP_GRANT_AMOUNT
        const val MSG_INSUFFICIENT = "포인트가 부족해요"
        const val MSG_BET_POINT_NOT_INTEGER = "걸 포인트는 정수로 입력해주세요"
        const val SETTLEMENT = "판돈은 이기거나 비긴 사람이 나눠 갖고, 그런 사람이 없으면 기권하지 않은 사람끼리 돌려받는다. 기권하면 건 포인트를 돌려받지 못한다."

        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("challenge_test")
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
        }
    }

    private var me = 0L
    private var minsu = 0L
    private var jiyeon = 0L

    @BeforeEach
    fun seed() {
        me = newUser(1L, "나")
        minsu = newUser(2L, "민수")
        jiyeon = newUser(3L, "지연")
        befriend(me, minsu)
        befriend(me, jiyeon)
        befriend(jiyeon, minsu)
    }

    @AfterEach
    fun reset() {
        try {
            assertLedgerInvariant()
        } finally {
            // point_ledger 는 users FK 라 CASCADE 로 함께 비워진다.
            jdbcTemplate.execute("TRUNCATE TABLE users, challenges CASCADE")
        }
    }

    // ─── 1. 생성 — 차감 / 잔액 부족 ─────────────────────────────

    @Test
    fun `POINT 생성은 신청자를 차감하고 BET_LOCK 을 남기며 응답 전부가 3필드로 나간다`() {
        val id = createPoint(me, listOf(minsu), 10_000L)

        assertEquals(GRANT - 10_000L, points(me))
        assertEquals(GRANT, points(minsu), "초대받은 사람은 수락 전까지 묶인 게 없다")
        assertEquals(listOf("BET_LOCK|$id|-10000"), ledger(me).drop(1))
        assertEquals(GRANT - 10_000L, getJson(me, "/api/v1/users/me").path("points").asLong(), "/users/me = 잔액")

        // 상세 — §0.2 3필드 + pot(서명자 1 × 10,000). 정산 전이라 payout 은 전원 null.
        val d = detail(me, id)
        assertEquals("POINT", d.path("betType").asText())
        assertTrue(d.has("betContent") && d.path("betContent").isNull)
        assertEquals(10_000L, d.path("betPoint").asLong())
        assertTrue(d.path("betPoint").isIntegralNumber, "JSON number")
        assertEquals(10_000L, d.path("pot").asLong())
        assertTrue(d.path("participants").all { it.has("payout") && it.path("payout").isNull })
        // §3.3 — POINT 내기 행은 1인당 금액, 천 단위 쉼표.
        assertTrue(d.path("contract").path("content").asText().contains("\n· 내기: 10,000 포인트\n"))

        // 받은 도전장 / 시작 대기 / 친구 전적 — 옛 `bet` 없이 3필드.
        val received = getJson(minsu, "/api/v1/challenges/received").path("challenges").single()
        assertBetFields(received, "POINT", null, 10_000L)
        val waiting = getJson(me, "/api/v1/challenges/waiting").path("challenges").single()
        assertBetFields(waiting, "POINT", null, 10_000L)
        val ongoing = getJson(me, "/api/v1/friends/$minsu/record").path("ongoing").single()
        assertBetFields(ongoing, "POINT", null, 10_000L)

        // 수락 → 수락자 차감, 판돈은 서명자 수 × betPoint.
        assertEquals("IN_PROGRESS", accept(minsu, id).path("status").asText())
        assertEquals(GRANT - 10_000L, points(minsu))
        assertEquals(listOf("BET_LOCK|$id|-10000"), ledger(minsu).drop(1))
        assertEquals(20_000L, detail(me, id).path("pot").asLong())
        val active = activeCard(me, id)
        assertBetFields(active, "POINT", null, 10_000L)
        assertTrue(active.has("myPayout") && active.path("myPayout").isNull, "정산 전 myPayout 은 null")
    }

    @Test
    fun `생성 잔액 부족은 700 이고 챌린지 참가자 계약서 알림이 하나도 남지 않으며 잔액이 그대로다`() {
        // notification-landing N7 §2 — 초대자도 부족하면 초대자 문구가 먼저 나간다. 이 테스트는 **신청자** 부족(롤백 경로)을
        // 보므로 초대자 민수는 판돈 이상을 갖게 준비한다.
        setGrantBalance(minsu, GRANT + 1)
        val raw = create(me, listOf(minsu), pointBet(GRANT + 1))

        assertEquals(ResponseCode.SNACKBAR_ERROR, raw.path("code").asInt())
        assertEquals(MSG_INSUFFICIENT, raw.path("message").asText())
        // 🔴 saveAndFlush 로 이미 INSERT 된 행이 롤백으로 사라져야 한다(계약 §2 효과).
        assertEquals(0, count("SELECT COUNT(*) FROM challenges"))
        assertEquals(0, count("SELECT COUNT(*) FROM challenge_participants"))
        assertEquals(0, count("SELECT COUNT(*) FROM contracts"))
        assertEquals(0, count("SELECT COUNT(*) FROM notifications"))
        assertEquals(GRANT, points(me))
        assertEquals(listOf("SIGNUP_GRANT|null|$GRANT"), ledger(me))
        assertTrue(getJson(minsu, "/api/v1/challenges/received").path("challenges").isEmpty)

        // 경계 — 잔액 전액은 걸 수 있다.
        val id = createPoint(me, listOf(minsu), GRANT)
        assertEquals(0L, points(me))
        assertEquals("PENDING", detail(me, id).path("status").asText())
    }

    // ─── 1-1. P19 — betPoint 는 정수 JSON number(Long 범위)만 ─────────

    /**
     * 🔴 P19 — 본문 형식 검사 단계(컨트롤러 진입 전)라 서비스의 어떤 검사보다 먼저 걸린다. 챌린지·참가자·계약서·원장이
     * 하나도 남지 않고 잔액이 그대로다. 기본 Long 역직렬화였다면 `10000.0`·`"10000"` 은 조용히 10000 으로 통과했다.
     */
    @Test
    fun `P19 - 정수가 아닌 betPoint 5종은 700 걸 포인트는 정수로 입력해주세요 이고 챌린지가 생기지 않으며 잔액이 그대로다`() {
        listOf("1.5", "10000.0", "\"10000\"", "true", "9223372036854775808").forEach { bad ->
            val raw = create(me, listOf(minsu), """"betType":"POINT","betContent":null,"betPoint":$bad""")

            assertEquals(ResponseCode.SNACKBAR_ERROR, raw.path("code").asInt(), "betPoint=$bad: $raw")
            assertEquals(true, raw.path("error").asBoolean(), "betPoint=$bad")
            assertEquals(MSG_BET_POINT_NOT_INTEGER, raw.path("message").asText(), "betPoint=$bad")
            assertEquals(0, count("SELECT COUNT(*) FROM challenges"), "betPoint=$bad — 챌린지 미생성")
            assertEquals(0, count("SELECT COUNT(*) FROM challenge_participants"), "betPoint=$bad")
            assertEquals(0, count("SELECT COUNT(*) FROM contracts"), "betPoint=$bad")
            assertEquals(GRANT, points(me), "betPoint=$bad — 잔액 불변")
            assertEquals(listOf("SIGNUP_GRANT|null|$GRANT"), ledger(me), "betPoint=$bad — 원장 불변")
        }
    }

    @Test
    fun `P19 - 정수 10000 은 정상이고 TEXT 의 betPoint null 과 키 누락도 정상이다`() {
        val point = createPoint(me, listOf(minsu), 10_000L)
        assertEquals(10_000L, detail(me, point).path("betPoint").asLong())
        assertEquals(GRANT - 10_000L, points(me))

        listOf(
            """"betType":"TEXT","betContent":"치킨","betPoint":null""",
            """"betType":"TEXT","betContent":"치킨"""",
        ).forEach { fields ->
            val raw = create(me, listOf(minsu), fields)
            assertEquals(ResponseCode.SUCCESS, raw.path("code").asInt(), "$fields: $raw")
        }
        assertEquals(3, count("SELECT COUNT(*) FROM challenges"))
        assertEquals(GRANT - 10_000L, points(me), "TEXT 는 잔액을 건드리지 않는다")
    }

    // ─── 1-2. P15 — 계약서 정산 문장 ───────────────────────────────

    /** P15 — 상세 `settlementSentence` 는 계약서 본문에 실린 그 문자열이다. POINT ⟺ non-null. */
    @Test
    fun `P15 - POINT 상세의 settlementSentence 는 본문에 그대로 들어 있고 TEXT 는 null 이다`() {
        // 2명 — 규칙 문장이 없으니 빈 줄 다음 첫 줄이 정산 문장, 그다음이 맺음말.
        val two = detail(me, createPoint(me, listOf(minsu), 10_000L))
        val sentence = two.path("settlementSentence").asText()
        assertEquals(SETTLEMENT, sentence)
        assertTrue(two.path("ruleSentence").isNull)
        val twoContent = two.path("contract").path("content").asText()
        assertTrue(twoContent.contains("\n\n$sentence\n서명한 맹세는 무를 수 없다."), twoContent)

        // 3명 — 규칙 문장 다음, 맺음말 앞.
        val three = detail(me, createPoint(me, listOf(minsu, jiyeon), 1_000L))
        val threeContent = three.path("contract").path("content").asText()
        assertEquals(SETTLEMENT, three.path("settlementSentence").asText())
        assertTrue(
            threeContent.contains(three.path("ruleSentence").asText() + "\n" + SETTLEMENT + "\n서명한 맹세는 무를 수 없다."),
            threeContent,
        )

        // TEXT — 키 존재 + null, 본문에도 없다.
        val textRaw = create(me, listOf(minsu), """"betType":"TEXT","betContent":"치킨","betPoint":null""")
        val text = detail(me, textRaw.path("data").path("challengeId").asLong())
        assertTrue(text.has("settlementSentence") && text.path("settlementSentence").isNull, text.toString())
        assertFalse(text.path("contract").path("content").asText().contains(SETTLEMENT))
        assertFalse(text.has("rejectRule"), "G29 — rejectRule 키 없음")
    }

    // ─── 2. 수락 잔액 부족 705 ────────────────────────────────────

    @Test
    fun `수락 잔액 부족은 705 이고 서명이 기록되지 않으며 잔액이 그대로다`() {
        // 도전장을 받은 **뒤** 민수가 다른 판에 70,000 을 걸어 30,000 만 남는다(가입 지급 100,000 — L2).
        // (notification-landing N7 §2 — 생성 시점에 초대자가 부족하면 생성이 700 으로 막히므로 "생성 뒤 잔액 변동" 경로로 준비)
        val id = createPoint(me, listOf(minsu), 40_000L)
        createPoint(minsu, listOf(jiyeon), 70_000L)
        val minsuLedgerBefore = ledger(minsu)

        val raw = rawJson(
            post("/api/v1/challenges/$id/accept").contentType(MediaType.APPLICATION_JSON)
                .content("""{"myMission":"책","signature":$SIGNATURE_FIELD}"""),
            minsu,
        )

        assertEquals(ResponseCode.ONE_BUTTON_DIALOG_ERROR, raw.path("code").asInt())
        assertEquals(MSG_INSUFFICIENT, raw.path("message").asText())
        assertEquals(30_000L, points(minsu))
        assertEquals(minsuLedgerBefore, ledger(minsu))
        // 서명 미기록 — 참가자 행이 응답 전 그대로다.
        assertEquals(
            1,
            count(
                "SELECT COUNT(*) FROM challenge_participants WHERE challenge_id = ? AND user_id = ? " +
                    "AND signed_at IS NULL AND signature_data IS NULL AND mission IS NULL AND NOT rejected",
                id, minsu,
            ),
        )
        val d = detail(me, id)
        assertEquals("PENDING", d.path("status").asText())
        assertEquals("WAITING", d.path("participants").single { it.path("userId").asLong() == minsu }.path("response").asText())
        assertEquals(40_000L, d.path("pot").asLong(), "판돈은 그대로 — 실패한 수락은 서명자를 늘리지 않는다")
        assertEquals(0, count("SELECT COUNT(*) FROM verifications WHERE challenge_id = ?", id))
    }

    // ─── 3. 동시 수락 경합 ─────────────────────────────────────────

    /**
     * 🔴 계약 §4 동시성 — 같은 사람이 두 기기에서 **서로 다른** 챌린지를 동시에 수락. 챌린지 행 잠금은 서로 다른 행이라
     * 막아 주지 않는다. 막는 것은 `UPDATE users SET points = points + :d WHERE ... AND points + :d >= 0` 한 문장뿐이다.
     */
    @Test
    fun `같은 사람의 동시 수락 2건이 겹쳐도 잔액은 음수가 되지 않고 한 건만 성공한다`() {
        val a = createPoint(me, listOf(minsu), 60_000L)
        val b = createPoint(jiyeon, listOf(minsu), 60_000L)
        val client = HttpClient.newHttpClient()
        val token = jwtTokenProvider.generateAccessToken(minsu)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = listOf(a, b).map { id ->
                pool.submit<JsonNode> {
                    start.await()
                    val req = HttpRequest.newBuilder(URI.create("http://localhost:$port/api/v1/challenges/$id/accept"))
                        .header("Authorization", "Bearer $token")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("""{"myMission":"책","signature":$SIGNATURE_FIELD}"""))
                        .build()
                    mapper.readTree(client.send(req, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8)).body())
                }
            }
            start.countDown()
            val codes = futures.map { it.get(30, TimeUnit.SECONDS) }.map { it.path("code").asInt() }.sorted()

            assertEquals(listOf(ResponseCode.SUCCESS, ResponseCode.ONE_BUTTON_DIALOG_ERROR), codes)
        } finally {
            pool.shutdownNow()
        }
        assertEquals(40_000L, points(minsu))
        assertEquals(1, count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ? AND reason = 'BET_LOCK'", minsu))
        assertEquals(1, count("SELECT COUNT(*) FROM challenges WHERE id IN (?, ?) AND status = 'IN_PROGRESS'", a, b))
        assertEquals(1, count("SELECT COUNT(*) FROM challenges WHERE id IN (?, ?) AND status = 'PENDING'", a, b))
    }

    // ─── 4. 환불 5경로 (계약 §5) ───────────────────────────────────

    /**
     * G29 — 옛 `환불 1 - CANCEL_ALL 거절 파기는 서명자 전원을 환불` 을 대체한다. 거절 규칙이 고정돼 "서명자 여럿이 있는데
     * 거절로 파기" 는 도달 불가다(파기는 대기 0 ∧ 서명 < 2 뿐). 서명자 여럿 환불은 취소·만료·탈퇴(환불 3~5)가 고정한다.
     * 옛 앱이 `"rejectRule":"CANCEL_ALL"` 을 보내도 200 이고 무시된다.
     */
    @Test
    fun `환불 1 - G29 3명 판에서 마지막 응답이 거절이면 파기가 아니라 시작이고 환불이 없다`() {
        val raw = create(me, listOf(minsu, jiyeon), pointBet(10_000L), extra = ""","rejectRule":"CANCEL_ALL"""")
        assertEquals(ResponseCode.SUCCESS, raw.path("code").asInt(), "옛 rejectRule 키는 무시하고 200: $raw")
        val id = raw.path("data").path("challengeId").asLong()
        accept(minsu, id)

        assertEquals("IN_PROGRESS", reject(jiyeon, id).path("status").asText())

        assertEquals(GRANT - 10_000L, points(me), "서명자 차감 유지")
        assertEquals(GRANT - 10_000L, points(minsu), "서명자 차감 유지")
        assertEquals(GRANT, points(jiyeon), "거절자는 묶인 적이 없다")
        assertEquals(listOf("BET_LOCK|$me|-10000", "BET_LOCK|$minsu|-10000"), challengeLedger(id), "환불 0 건")
        assertEquals(20_000L, detail(me, id).path("pot").asLong())
    }

    @Test
    fun `환불 2 - 서명자가 2명 미만으로 파기되면 신청자를 환불한다`() {
        val id = createPoint(me, listOf(minsu, jiyeon), 10_000L)

        assertEquals("PENDING", reject(minsu, id).path("status").asText())
        assertEquals(GRANT - 10_000L, points(me), "아직 파기 전 — 묶여 있다")
        assertEquals("REJECTED", reject(jiyeon, id).path("status").asText())

        assertEquals(GRANT, points(me))
        assertEquals(listOf("BET_LOCK|$me|-10000", "BET_REFUND|$me|10000"), challengeLedger(id))
    }

    @Test
    fun `환불 3 - 신청 취소는 서명자 전원을 환불하고 챌린지가 지워져도 원장은 남는다`() {
        val id = createPoint(me, listOf(minsu, jiyeon), 10_000L)
        accept(minsu, id)

        body(delete("/api/v1/challenges/$id"), me)

        assertEquals(0, count("SELECT COUNT(*) FROM challenges WHERE id = ?", id))
        assertEquals(GRANT, points(me))
        assertEquals(GRANT, points(minsu))
        // 🔴 challenge_id 에 FK 가 없어 물리 삭제 뒤에도 남는다(계약 §9).
        assertEquals(
            listOf("BET_LOCK|$me|-10000", "BET_LOCK|$minsu|-10000", "BET_REFUND|$me|10000", "BET_REFUND|$minsu|10000"),
            challengeLedger(id),
        )
    }

    @Test
    fun `환불 4 - 만료는 서명자 전원을 환불하고 다시 돌려도 이중 환불이 없다`() {
        val id = createPoint(me, listOf(minsu, jiyeon), 10_000L)
        accept(minsu, id)

        assertTrue(judgementService.expire(id))
        assertFalse(judgementService.expire(id), "멱등 — PENDING 이 아니면 건너뛴다")

        assertEquals("EXPIRED", jdbcTemplate.queryForObject("SELECT status FROM challenges WHERE id = ?", String::class.java, id))
        assertEquals(GRANT, points(me))
        assertEquals(GRANT, points(minsu))
        assertEquals(GRANT, points(jiyeon))
        assertEquals(
            listOf("BET_LOCK|$me|-10000", "BET_LOCK|$minsu|-10000", "BET_REFUND|$me|10000", "BET_REFUND|$minsu|10000"),
            challengeLedger(id),
        )
    }

    /**
     * point-ledger L13 개정 — 옛 `환불 5`(탈퇴 트랜잭션이 보낸 포인트 PENDING 의 서명자 전원을 환불 후 삭제하고 받은 PENDING 의
     * 내 몫은 묶인 채 둔다)는 **도달 불가**가 됐다: 탈퇴자가 서명한 대기·진행 포인트 판이 있으면 탈퇴 자체가 705 다. 탈퇴 트랜잭션도
     * 같은 검사를 다시 해(경합 대비) 아무것도 쓰지 않고 롤백된다. 보낸 PENDING 환불 코드는 텍스트 판에는 의미가 없어 실제로는
     * 쓰이지 않는다(🟡 보고) — 이 테스트는 "막힌다 · 아무것도 바뀌지 않는다" 를 고정한다.
     */
    @Test
    fun `환불 5 - L13 서명한 보낸·받은 포인트 PENDING 이 있으면 탈퇴 트랜잭션이 705 로 롤백되고 환불·삭제가 일어나지 않는다`() {
        val sent = createPoint(me, listOf(minsu, jiyeon), 10_000L)
        accept(minsu, sent)
        val received = createPoint(jiyeon, listOf(me, minsu), 5_000L)
        accept(me, received)
        assertEquals(GRANT - 15_000L, points(me))

        val e = assertThrows<OneButtonDialogException> { withdrawalWorker.anonymize(me, KstTime.now()) }
        assertEquals("진행 중인 포인트 내기가 끝난 뒤 탈퇴할 수 있어요", e.message)

        assertEquals(1, count("SELECT COUNT(*) FROM challenges WHERE id = ?", sent), "보낸 PENDING 은 그대로")
        assertEquals(GRANT - 15_000L, points(me), "환불 없음 — 두 판 모두 묶인 채")
        assertEquals(GRANT - 10_000L, points(minsu))
        assertEquals(listOf("BET_LOCK|$me|-10000", "BET_LOCK|$minsu|-10000"), challengeLedger(sent))
        assertEquals(listOf("BET_LOCK|$me|-5000", "BET_LOCK|$jiyeon|-5000"), challengeLedger(received))
        assertEquals("ACTIVE", jdbcTemplate.queryForObject("SELECT status FROM users WHERE id = ?", String::class.java, me))
    }

    // ─── 5. 정산 (계약 §6) ─────────────────────────────────────────

    /**
     * L5 나머지 — 진 사람(지연) 1명의 몫 10,001 을 받는 사람 2명이 나누면 5,000 + 나머지 1. 나머지는 받는 사람 중
     * 문서 순서(신청자 → 초대 순) 첫 사람. 배치 재실행은 `status == IN_PROGRESS` 가드에서 멈춰 원장이 늘지 않는다.
     */
    @Test
    fun `judge 는 서명자 전원 payout 을 확정하고 재실행해도 중복 정산이 없으며 Σpayout = pot 이다`() {
        val id = createPoint(me, listOf(minsu, jiyeon), 10_001L)
        accept(minsu, id)
        assertEquals("IN_PROGRESS", accept(jiyeon, id).path("status").asText())
        verify(id, me)
        verify(id, minsu)

        assertTrue(judgementService.judge(id))
        val ledgerAfterFirst = challengeLedger(id)
        assertFalse(judgementService.judge(id), "멱등 — COMPLETED 는 건너뛴다")
        assertEquals(ledgerAfterFirst, challengeLedger(id), "재실행이 원장을 늘리지 않는다")

        val payouts = payoutByUser(id)
        assertEquals(mapOf(me to 15_002L, minsu to 15_001L, jiyeon to 0L), payouts)
        assertEquals(30_003L, payouts.values.sumOf { it ?: 0L }, "Σpayout = pot (소멸 없음)")
        assertEquals(GRANT - 10_001L + 15_002L, points(me))
        assertEquals(GRANT - 10_001L + 15_001L, points(minsu))
        assertEquals(GRANT - 10_001L, points(jiyeon))
        // 원장 — 서명자 전원 RELEASE, 지연 → 나 5,001 / 민수 5,000 (쌍마다 두 줄, 상대방 = 서로).
        assertEquals(
            listOf(
                "BET_LOCK|$me|-10001|-", "BET_LOCK|$minsu|-10001|-", "BET_LOCK|$jiyeon|-10001|-",
                "BET_RELEASE|$me|10001|-", "BET_RELEASE|$minsu|10001|-", "BET_RELEASE|$jiyeon|10001|-",
                "BET_TRANSFER|$me|5001|$jiyeon", "BET_TRANSFER|$minsu|5000|$jiyeon",
                "BET_TRANSFER|$jiyeon|-5001|$me", "BET_TRANSFER|$jiyeon|-5000|$minsu",
            ).sorted(),
            challengeLedgerWithCounterparty(id).sorted(),
        )
        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE reason = 'BET_PAYOUT'"), "BET_PAYOUT 은 더 쓰지 않는다")
        // 뷰(L15) = 원장 합산 — 쌍마다 내 장부 = −상대 장부.
        assertEquals(5_001L, friendBalance(me, jiyeon))
        assertEquals(-5_001L, friendBalance(jiyeon, me))
        assertEquals(-5_000L, friendBalance(jiyeon, minsu))
        assertEquals(null, friendBalance(me, minsu), "서로 오간 게 없는 쌍은 행이 없다")

        // 응답 — 상세 payout / pot, 홈·보관함 myPayout, 친구 전적 3필드.
        val d = detail(me, id)
        assertEquals(30_003L, d.path("pot").asLong())
        assertEquals(
            mapOf(me to 15_002L, minsu to 15_001L, jiyeon to 0L),
            d.path("participants").associate { it.path("userId").asLong() to it.path("payout").asLong() },
        )
        assertTrue(d.path("participants").all { it.path("payout").isIntegralNumber }, "정산 후 SIGNED 전원 non-null number")
        assertEquals(0L, activeCard(jiyeon, id).path("myPayout").asLong(), "받은 게 없으면 0 (null 아님)")
        val history = getJson(me, "/api/v1/challenges/history").path("histories").single { it.path("challengeId").asLong() == id }
        assertBetFields(history, "POINT", null, 10_001L)
        assertEquals(15_002L, history.path("myPayout").asLong())
        val past = getJson(me, "/api/v1/friends/$minsu/challenges").path("challenges").single()
        assertBetFields(past, "POINT", null, 10_001L)
        assertFalse(past.has("myPayout"), "친구 전적은 지급액을 내리지 않는다(계약 §8)")
    }

    @Test
    fun `받는 사람이 없으면 소멸 없이 기권하지 않은 전원이 자기 몫을 돌려받는다 (L4)`() {
        val id = createPoint(me, listOf(minsu), 7_000L)
        accept(minsu, id)

        assertTrue(judgementService.judge(id))

        assertEquals(mapOf(me to 7_000L, minsu to 7_000L), payoutByUser(id))
        assertEquals(
            listOf("BET_LOCK|$me|-7000", "BET_LOCK|$minsu|-7000", "BET_RELEASE|$me|7000", "BET_RELEASE|$minsu|7000"),
            challengeLedger(id),
            "흐름 없음 — BET_TRANSFER 0행",
        )
        assertEquals(GRANT, points(me))
        assertEquals(GRANT, points(minsu))
    }

    /** 정산 경로 ② 1:1 기권 · ③ 그룹에서 1명 남는 기권 — 둘 다 judge 를 거친다. 진행 중 그룹 기권자는 종료 전 null. */
    @Test
    fun `기권 정산 - 그룹 기권자는 종료 전 payout null 이고 1명 남는 기권에서 정산된다`() {
        val id = createPoint(me, listOf(minsu, jiyeon), 1_000L)
        accept(minsu, id)
        accept(jiyeon, id)

        assertEquals("IN_PROGRESS", forfeit(minsu, id).path("status").asText())
        val mid = detail(me, id).path("participants").single { it.path("userId").asLong() == minsu }
        assertEquals("LOSE", mid.path("outcome").asText())
        assertTrue(mid.path("payout").isNull, "🔴 진행 중 그룹의 기권자 payout 은 종료 전까지 null(§0.4)")
        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE challenge_id = ? AND reason <> 'BET_LOCK'", id), "종료 전 정산 원장 0")

        assertEquals("COMPLETED", forfeit(jiyeon, id).path("status").asText())
        assertEquals(mapOf(me to 3_000L, minsu to 0L, jiyeon to 0L), payoutByUser(id))
        assertEquals(GRANT + 2_000L, points(me))
        val settledLedger = challengeLedger(id)
        assertEquals(4, count("SELECT COUNT(*) FROM point_ledger WHERE challenge_id = ? AND reason = 'BET_TRANSFER'", id), "민수→나, 지연→나 각 두 줄")
        assertFalse(judgementService.judge(id), "기권 후 배치가 돌아도 중복 정산 없음")
        assertEquals(settledLedger, challengeLedger(id))
    }

    // ─── 6. TEXT 회귀 ──────────────────────────────────────────────

    /** TEXT 판은 포인트를 한 푼도 움직이지 않고, 계약서 본문은 point-bet 이전과 바이트 동일하다(§3.3). */
    @Test
    fun `TEXT 판은 원장 0 건이고 계약서 본문이 이전과 바이트 동일하다`() {
        val id = create(
            me, listOf(minsu),
            """"betType":"TEXT","betContent":"치킨 사기","betPoint":null""",
        ).let { assertEquals(ResponseCode.SUCCESS, it.path("code").asInt(), it.toString()); it.path("data").path("challengeId").asLong() }
        accept(minsu, id)
        verify(id, me)
        assertTrue(judgementService.judge(id))

        assertEquals(0, count("SELECT COUNT(*) FROM point_ledger WHERE challenge_id = ?", id))
        listOf(me, minsu).forEach { assertEquals(GRANT, points(it)) }
        assertTrue(jdbcTemplate.queryForList("SELECT payout FROM challenge_participants WHERE challenge_id = ?", id).all { it["payout"] == null })

        val d = detail(me, id)
        assertBetFields(d, "TEXT", "치킨 사기", null)
        assertTrue(d.path("pot").isNull)
        assertTrue(d.path("participants").all { it.path("payout").isNull })
        assertTrue(activeCard(me, id).path("myPayout").isNull, "TEXT 는 정산 후에도 myPayout null")

        val today = KstTime.today().format(DateTimeFormatter.ofPattern("yyyy년 M월 d일"))
        val expected = "영혼의 맹세\n\n" +
            "$today, 나와 민수는\n" +
            "아래의 약속을 걸고 맹세한다.\n\n" +
            "· 나의 미션: 운동\n" +
            "· 민수의 미션: 미션$minsu\n" +
            "· 내기: 치킨 사기\n" +
            "· 마감: $today 24:00\n\n" +
            "서명한 맹세는 무를 수 없다."
        val content = jdbcTemplate.queryForObject("SELECT content FROM contracts WHERE challenge_id = ?", String::class.java, id)!!
        assertEquals(expected, content)
        assertTrue(expected.toByteArray(Charsets.UTF_8).contentEquals(content.toByteArray(Charsets.UTF_8)))
    }

    // ─── 7. MANDATORY 전파 ─────────────────────────────────────────

    /**
     * 🔴 `PointService` 전 메서드는 `Propagation.MANDATORY` — 바깥 트랜잭션 없이 부르면 **아무것도 쓰기 전에** 거부한다.
     * 단위 fake 테스트는 프록시가 없어 이걸 못 본다.
     */
    @Test
    fun `PointService 는 트랜잭션 밖 호출을 거부하고 안에서는 동작한다`() {
        val now = KstTime.now()
        val sample = oneOnOne(
            id = 999L, challengerId = me, opponentId = minsu, challengerMission = "m", opponentMission = "m",
            betContent = "unused", challengeDate = KstTime.today(), deadline = now.plusDays(1),
            status = ChallengeStatus.PENDING, result = null, createdAt = now, completedAt = null, forfeitedBy = null,
            bet = Bet.Point(1L),
        )
        val before = ledger(me)

        assertThrows<IllegalTransactionStateException> { pointService.lockStake(999L, Bet.Point(1L), me, now) }
        assertThrows<IllegalTransactionStateException> { pointService.refundSigned(listOf(sample), now) }
        assertThrows<IllegalTransactionStateException> { pointService.settle(sample, now) }
        assertThrows<IllegalTransactionStateException> { pointService.grantSignup(me, now) }
        assertEquals(before, ledger(me), "거부된 호출은 원장에 흔적이 없다")
        assertEquals(GRANT, points(me))

        // 트랜잭션 안에서는 같은 호출이 통과한다 — 롤백하면 흔적도 사라진다.
        TransactionTemplate(transactionManager).execute { status ->
            assertTrue(pointService.lockStake(999L, Bet.Point(1L), me, now))
            status.setRollbackOnly()
        }
        assertEquals(GRANT, points(me))
        assertEquals(before, ledger(me))
    }

    // ─── 8. 지급 1회 (부분 유니크) ──────────────────────────────────

    @Test
    fun `지급은 사용자당 1회 - 이미 SIGNUP_GRANT 를 받은 사람의 두 번째 지급은 DB 가 거부한다`() {
        assertThrows<Exception> {
            TransactionTemplate(transactionManager).execute { pointService.grantSignup(me, KstTime.now()) }
        }
        assertEquals(GRANT, points(me))
        assertEquals(listOf("SIGNUP_GRANT|null|$GRANT"), ledger(me))
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun assertLedgerInvariant() {
        val rows = jdbcTemplate.queryForList(
            "SELECT u.id, u.points, COALESCE((SELECT SUM(l.amount) FROM point_ledger l WHERE l.user_id = u.id), 0) AS total FROM users u",
        )
        rows.forEach {
            val p = (it["points"] as Number).toLong()
            assertEquals(p, (it["total"] as Number).toLong(), "사용자 ${it["id"]} — points = Σ원장")
            assertTrue(p >= 0, "사용자 ${it["id"]} 잔액 음수: $p")
        }
    }

    private fun assertBetFields(node: JsonNode, type: String, content: String?, point: Long?) {
        assertEquals(type, node.path("betType").asText(), node.toString())
        assertTrue(node.has("betContent") && node.has("betPoint"), "3필드 키가 있어야 한다: $node")
        assertFalse(node.has("bet"), "옛 bet 키가 없어야 한다: $node")
        if (content == null) assertTrue(node.path("betContent").isNull, node.toString())
        else assertEquals(content, node.path("betContent").asText())
        if (point == null) assertTrue(node.path("betPoint").isNull, node.toString())
        else {
            assertTrue(node.path("betPoint").isIntegralNumber, "betPoint 는 JSON number: $node")
            assertEquals(point, node.path("betPoint").asLong())
        }
    }

    private fun pointBet(amount: Long) = """"betType":"POINT","betContent":null,"betPoint":$amount"""

    /** [extra] = 본문 끝에 덧붙일 원문 JSON 조각(`,"키":값`) — 옛 앱의 rejectRule 같은 알 수 없는 키를 보낼 때. */
    private fun create(by: Long, invitees: List<Long>, betFields: String, extra: String = ""): JsonNode {
        return rawJson(
            post("/api/v1/challenges").contentType(MediaType.APPLICATION_JSON).content(
                """{"opponentIds":${invitees.joinToString(",", "[", "]")},"myMission":"운동",$betFields,""" +
                    """"challengeDate":"${KstTime.today()}","signature":$SIGNATURE_FIELD$extra}""",
            ),
            by,
        )
    }

    private fun createPoint(by: Long, invitees: List<Long>, amount: Long): Long {
        val raw = create(by, invitees, pointBet(amount))
        assertEquals(ResponseCode.SUCCESS, raw.path("code").asInt(), "생성 실패: $raw")
        return raw.path("data").path("challengeId").asLong()
    }

    private fun accept(userId: Long, id: Long): JsonNode = body(
        post("/api/v1/challenges/$id/accept").contentType(MediaType.APPLICATION_JSON)
            .content("""{"myMission":"미션$userId","signature":$SIGNATURE_FIELD}"""),
        userId,
    )

    private fun reject(userId: Long, id: Long): JsonNode = body(post("/api/v1/challenges/$id/reject"), userId)
    private fun forfeit(userId: Long, id: Long): JsonNode = body(post("/api/v1/challenges/$id/forfeit"), userId)
    private fun detail(userId: Long, id: Long): JsonNode = body(get("/api/v1/challenges/$id"), userId)
    private fun getJson(userId: Long, path: String): JsonNode = body(get(path), userId)
    private fun activeCard(userId: Long, id: Long): JsonNode =
        getJson(userId, "/api/v1/challenges/active").path("activeChallenges").single { it.path("challengeId").asLong() == id }

    private fun rawJson(b: MockHttpServletRequestBuilder, userId: Long): JsonNode {
        val raw = mockMvc.perform(b.header("Authorization", "Bearer ${jwtTokenProvider.generateAccessToken(userId)}"))
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        return mapper.readTree(raw)
    }

    private fun body(b: MockHttpServletRequestBuilder, userId: Long): JsonNode {
        val root = rawJson(b, userId)
        assertEquals(ResponseCode.SUCCESS, root.path("code").asInt(), "실패 응답: $root")
        return root.path("data")
    }

    /** 판정 입력 — 인증 완료로 만든다(사진 업로드 경로는 이 테스트의 관심사가 아니다). */
    private fun verify(challengeId: Long, userId: Long) {
        val n = jdbcTemplate.update(
            "UPDATE verifications SET status = 'VERIFIED', photo_url = 'k', verified_at = LOCALTIMESTAMP " +
                "WHERE challenge_id = ? AND user_id = ?",
            challengeId, userId,
        )
        assertEquals(1, n)
    }

    private fun points(userId: Long): Long =
        jdbcTemplate.queryForObject("SELECT points FROM users WHERE id = ?", Long::class.java, userId)!!

    /** 사용자 원장 — `reason|challengeId|amount`, id 순. */
    private fun ledger(userId: Long): List<String> = jdbcTemplate.query(
        "SELECT reason, challenge_id, amount FROM point_ledger WHERE user_id = ? ORDER BY id",
        { rs, _ -> "${rs.getString(1)}|${rs.getObject(2)}|${rs.getLong(3)}" },
        userId,
    )

    /** 챌린지 원장 — `reason|userId|amount`, (reason, userId) 순. */
    private fun challengeLedger(challengeId: Long): List<String> = jdbcTemplate.query(
        "SELECT reason, user_id, amount FROM point_ledger WHERE challenge_id = ? ORDER BY reason, user_id",
        { rs, _ -> "${rs.getString(1)}|${rs.getLong(2)}|${rs.getLong(3)}" },
        challengeId,
    )

    private fun payoutByUser(challengeId: Long): Map<Long, Long?> = jdbcTemplate.query(
        "SELECT user_id, payout FROM challenge_participants WHERE challenge_id = ? AND signed_at IS NOT NULL",
        { rs, _ -> rs.getLong(1) to (rs.getObject(2) as Number?)?.toLong() },
        challengeId,
    ).toMap()

    /** 챌린지 원장 + 상대방 — `reason|userId|amount|counterparty(-)`. */
    private fun challengeLedgerWithCounterparty(challengeId: Long): List<String> = jdbcTemplate.query(
        "SELECT reason, user_id, amount, counterparty_user_id FROM point_ledger WHERE challenge_id = ?",
        { rs, _ -> "${rs.getString(1)}|${rs.getLong(2)}|${rs.getLong(3)}|${rs.getObject(4) ?: "-"}" },
        challengeId,
    )

    /** 뷰 `friend_point_balances`(V19) — 행이 없으면 null. */
    private fun friendBalance(userId: Long, friendId: Long): Long? = jdbcTemplate.query(
        "SELECT balance FROM friend_point_balances WHERE user_id = ? AND friend_id = ?",
        { rs, _ -> rs.getLong(1) },
        userId, friendId,
    ).singleOrNull()

    private fun count(sql: String, vararg args: Any): Int = jdbcTemplate.queryForObject(sql, Int::class.java, *args)!!

    private fun newUser(kakaoId: Long, nickname: String): Long {
        val now = KstTime.now()
        val id = userJpaRepository.save(
            UserEntity(
                id = null,
                kakaoId = kakaoId,
                nickname = nickname,
                profileImageUrl = null,
                phoneNumber = null,
                phoneVerified = false,
                fcmToken = null,
                status = UserStatus.ACTIVE.name,
                createdAt = now,
                updatedAt = now,
            ),
        ).id!!
        // 실제 가입과 같은 경로(조건부 UPDATE + 원장 1행)로 100,000 을 준다 — points = Σ원장 이 처음부터 성립한다.
        TransactionTemplate(transactionManager).executeWithoutResult { pointService.grantSignup(id, now) }
        return id
    }

    /**
     * 챌린지 원장이 없는 사용자의 잔액을 [target] 으로 — 가입 지급 행 금액을 함께 바꿔 points = Σ원장 을 유지한다
     * (E2E `setBalance`·`play.sh cmd_balance` 와 같은 방식).
     */
    private fun setGrantBalance(userId: Long, target: Long) {
        check(count("SELECT COUNT(*) FROM point_ledger WHERE user_id = ? AND challenge_id IS NOT NULL", userId) == 0)
        jdbcTemplate.update("UPDATE point_ledger SET amount = ? WHERE user_id = ? AND challenge_id IS NULL AND reason = 'SIGNUP_GRANT'", target, userId)
        jdbcTemplate.update("UPDATE users SET points = ? WHERE id = ?", target, userId)
    }

    private fun befriend(a: Long, b: Long) {
        friendshipJpaRepository.save(
            FriendshipEntity(
                id = null,
                requesterId = a,
                receiverId = b,
                status = FriendshipStatus.ACCEPTED.name,
                createdAt = KstTime.now(),
                acceptedAt = KstTime.now(),
            ),
        )
    }
}
