package com.lwg.challenge.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lwg.challenge.core.auth.JwtTokenProvider
import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.infra.entity.auth.UserEntity
import com.lwg.challenge.infra.entity.friend.FriendshipEntity
import com.lwg.challenge.infra.jpa.auth.UserJpaRepository
import com.lwg.challenge.infra.jpa.friend.FriendshipJpaRepository
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIf
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer

/**
 * 그룹 챌린지 왕복 — 실제 Postgres + Flyway V1~V18 + JPQL (group-challenge T-B5, G29 거절 규칙 고정).
 *
 * 🔴 서비스 단위 테스트는 fake 저장소라 **JPQL 술어**(서명한 당사자·기권 제외·응답 대기)를 증명하지 못한다. 여기서
 * HTTP 로 생성 → 부분 응답 → 지금 시작/자동 시작 → 기권 → 판정까지 밟고, 목록마다 *"누구에게 보이는가"* 를 본다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@EnabledIf(
    value = "com.lwg.challenge.integration.GroupChallengeIntegrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class GroupChallengeIntegrationTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var userJpaRepository: UserJpaRepository
    @Autowired lateinit var friendshipJpaRepository: FriendshipJpaRepository
    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider
    @Autowired lateinit var jdbcTemplate: JdbcTemplate

    companion object {
        const val SIGNATURE = """{"v":1,"g":1000,"s":[[100,200,110,210]]}"""
        val SIGNATURE_FIELD = "\"" + SIGNATURE.replace("\"", "\\\"") + "\""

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
    private var hyunwoo = 0L
    private var soyoung = 0L

    @BeforeEach
    fun seed() {
        me = newUser(1L, "나")
        minsu = newUser(2L, "민수")
        jiyeon = newUser(3L, "지연")
        hyunwoo = newUser(4L, "현우")
        soyoung = newUser(5L, "소영")
        listOf(minsu, jiyeon, hyunwoo, soyoung).forEach { befriend(me, it) }
    }

    @AfterEach
    fun reset() {
        jdbcTemplate.execute("TRUNCATE TABLE users, challenges CASCADE")
    }

    // ─── 1. 남은 사람끼리 — 부분 수락 → 지금 시작 → 기권 → 판정 ───────

    @Test
    fun `남은 사람끼리 왕복 - 부분 수락 후 지금 시작하면 대기자는 빠지고 목록마다 보이는 사람이 갈린다`() {
        val id = create(listOf(minsu, jiyeon, hyunwoo, soyoung), null)

        // 받은 도전장: 초대받은 4명 각자에게.
        listOf(minsu, jiyeon, hyunwoo, soyoung).forEach { assertEquals(listOf(id), receivedIds(it), "user=$it") }
        assertEquals(listOf(id), waitingIds(me), "신청자의 시작 대기")
        assertFalse(detail(me).path("canStartNow").asBoolean(), "서명 1명 — G23①")

        assertEquals("PENDING", accept(minsu, id).path("status").asText())
        assertEquals("PENDING", accept(jiyeon, id).path("status").asText())
        assertEquals("PENDING", reject(soyoung, id).path("status").asText())

        // 🔴 JPQL — 서명하면 받은 도전장에서 빠지고 시작 대기로, 거절하면 둘 다에서 빠진다.
        assertTrue(receivedIds(minsu).isEmpty())
        assertEquals(listOf(id), waitingIds(minsu))
        assertTrue(receivedIds(soyoung).isEmpty())
        assertTrue(waitingIds(soyoung).isEmpty())
        assertEquals(listOf(id), receivedIds(hyunwoo), "아직 대기 중인 사람에겐 받은 도전장")
        // G27 — 친구 전적 진행 중 카드의 목적지는 myResponse 로 정한다. 민수는 신청자가 아니지만 이미 서명했다.
        val minsuView = getJson(minsu, "/api/v1/friends/$me/record").path("ongoing").single()
        assertFalse(minsuView.path("sentByMe").asBoolean())
        assertEquals("SIGNED", minsuView.path("myResponse").asText())
        assertEquals("WAITING", getJson(hyunwoo, "/api/v1/friends/$me/record").path("ongoing").single().path("myResponse").asText())

        val pending = detail(me)
        assertTrue(pending.path("canStartNow").asBoolean())
        assertEquals(listOf(me, minsu, jiyeon, hyunwoo, soyoung), pending.path("participants").map { it.path("userId").asLong() })
        assertEquals(
            listOf("SIGNED", "SIGNED", "SIGNED", "WAITING", "REJECTED"),
            pending.path("participants").map { it.path("response").asText() },
        )
        // 수락자 시점 — 나 → 신청자 → 나머지 (계약 §0.4).
        assertEquals(listOf(jiyeon, me, minsu, hyunwoo, soyoung), detail(jiyeon).path("participants").map { it.path("userId").asLong() })
        assertFalse(detail(jiyeon).path("canStartNow").asBoolean(), "신청자만")

        assertEquals("IN_PROGRESS", startNow(me, id).path("status").asText())

        // 시작 = 서명자 3명의 인증 행 + 계약서 확정. 현우는 미응답 → 거절 처리(G9).
        assertEquals(3, count("SELECT COUNT(*) FROM verifications WHERE challenge_id = ?", id))
        assertEquals(1, count("SELECT COUNT(*) FROM contracts WHERE challenge_id = ? AND is_finalized", id))
        assertEquals(1, count("SELECT COUNT(*) FROM challenge_participants WHERE challenge_id = ? AND user_id = ? AND rejected", id, hyunwoo))
        val content = detail(me).path("contract").path("content").asText()
        assertTrue(content.contains(", 나, 민수, 지연은\n"), content)
        // G24 — 상세의 규칙 문장은 본문에 실린 그 문자열이다(앱은 본문을 파싱하지 않는다).
        val sentence = detail(me).path("ruleSentence").asText()
        assertEquals("거절하거나 시작 전까지 응답하지 않은 사람은 빠지고, 남은 사람끼리 맹세를 지킨다.", sentence)
        assertTrue(content.contains(sentence + "\n서명한 맹세는 무를 수 없다."), content)
        assertFalse(content.contains("현우"), content)

        // 진행 중 목록: 서명한 당사자만. others 는 나를 뺀 서명자, 신청자 → 초대 순.
        assertEquals(listOf(minsu, jiyeon), activeCard(me, id).path("others").map { it.path("userId").asLong() })
        assertTrue(activeIds(hyunwoo).isEmpty(), "빠진 사람의 진행 중에는 없다")
        assertTrue(activeIds(soyoung).isEmpty())
        // 빠진 사람도 참가자라 상세는 열 수 있다 — 응답이 REJECTED 로 보인다.
        assertEquals("REJECTED", detail(hyunwoo).path("participants").first().path("response").asText())

        // 기권 — 남은 2명(나·지연) → 계속. 🔴 Q1: 기권자의 진행 중에서 빠진다.
        val forfeited = forfeit(minsu, id)
        assertEquals("IN_PROGRESS", forfeited.path("status").asText())
        assertTrue(forfeited.path("completedAt").isNull)
        assertTrue(activeIds(minsu).isEmpty(), "기권자는 진행 중에서 빠진다 (Q1)")
        assertEquals(listOf(id), activeIds(me))
        val minsuInMyCard = activeCard(me, id).path("others").first { it.path("userId").asLong() == minsu }
        assertTrue(minsuInMyCard.path("forfeited").asBoolean())
        assertEquals("LOSE", detail(me).path("participants").first { it.path("userId").asLong() == minsu }.path("outcome").asText())
        assertEquals(0, count("SELECT COUNT(*) FROM user_stats WHERE user_id = ?", minsu), "Q4 — 전적은 종료 때")

        // 지연이 기권 → 남은 1명(나) → 즉시 승, 종료.
        val ended = forfeit(jiyeon, id)
        assertEquals("COMPLETED", ended.path("status").asText())
        assertEquals("WIN", detail(me).path("participants").first().path("outcome").asText())
        assertEquals(3, count("SELECT COUNT(*) FROM user_stats WHERE user_id IN (?, ?, ?) AND total_challenges = 1", me, minsu, jiyeon))
        assertEquals(0, count("SELECT COUNT(*) FROM user_stats WHERE user_id IN (?, ?)", hyunwoo, soyoung), "당사자 아닌 사람은 전적 없음")

        // 보관함 others = 서명한 나머지.
        val history = getJson(me, "/api/v1/challenges/history").path("histories").single { it.path("challengeId").asLong() == id }
        assertEquals(listOf("민수", "지연"), history.path("others").map { it.path("nickname").asText() })
        assertEquals("WIN", history.path("myResult").asText())

        // 친구 전적(G6) — 나-민수 쌍: 민수 기권, 나 미인증·비기권 → 쌍으로도 나 WIN. 3명 판 라벨.
        val record = getJson(me, "/api/v1/friends/$minsu/record").path("score")
        assertEquals(1, record.path("myWins").asInt())
        val past = getJson(me, "/api/v1/friends/$minsu/challenges").path("challenges").single()
        assertEquals(3, past.path("participantCount").asInt())
        // 나-현우는 두 사람의 판이 아니다(현우 제외).
        assertTrue(getJson(me, "/api/v1/friends/$hyunwoo/challenges").path("challenges").isEmpty)
    }

    // ─── 2. G29 — 거절 규칙 고정(항상 남은 사람끼리) ─────────────────

    /**
     * 🔴 G29 — 옛 앱이 `"rejectRule":"CANCEL_ALL"` 을 보내도 200 이고 **무시**된다(알 수 없는 키). 3명 판에서 한 명이
     * 거절해도 파기되지 않고, 대기자가 남아 있으면 PENDING, 남은 대기자가 서명하면 서명자 2명으로 시작한다.
     */
    @Test
    fun `G29 - 옛 앱이 CANCEL_ALL 을 보내도 무시되고 3명 판의 거절은 파기하지 않는다`() {
        val id = create(listOf(minsu, jiyeon), "CANCEL_ALL")
        val created = detail(me)
        assertFalse(created.has("rejectRule"), "응답에 rejectRule 키가 없다")
        assertEquals(
            "거절하거나 시작 전까지 응답하지 않은 사람은 빠지고, 남은 사람끼리 맹세를 지킨다.",
            created.path("ruleSentence").asText(),
            "CANCEL_ALL 을 보냈어도 본문 규칙은 남은 사람끼리다",
        )
        val before = created.path("contract").path("content").asText()

        // 지연 거절 — 민수가 아직 대기 중이라 파기가 아니라 PENDING.
        assertEquals("PENDING", reject(jiyeon, id).path("status").asText())
        assertEquals(listOf(id), waitingIds(me), "파기되지 않았으니 신청자의 시작 대기에 남는다")
        assertEquals(listOf(id), receivedIds(minsu), "남은 대기자에겐 여전히 받은 도전장")
        assertEquals(0, count("SELECT COUNT(*) FROM verifications WHERE challenge_id = ?", id))
        // 진행 중인 판의 거절은 계약서를 남은 사람으로 다시 렌더한다(파기된 판만 마지막 모습 그대로) — 규칙 문장은 유지.
        val after = detail(me).path("contract").path("content").asText()
        assertTrue(before.contains("지연") && !after.contains("지연"), after)
        assertTrue(after.contains("거절하거나 시작 전까지 응답하지 않은 사람은 빠지고, 남은 사람끼리 맹세를 지킨다.\n서명한 맹세는 무를 수 없다."), after)

        // 민수 서명 — 대기 0 · 서명 2 → 자동 시작.
        assertEquals("IN_PROGRESS", accept(minsu, id).path("status").asText())
        assertEquals(2, count("SELECT COUNT(*) FROM verifications WHERE challenge_id = ?", id))
        assertEquals(listOf(minsu), activeCard(me, id).path("others").map { it.path("userId").asLong() })
    }

    /** 2명 판의 거절은 현행대로 파기(REJECTED)다 — 남는 서명자가 1명뿐이다. */
    @Test
    fun `G29 - 1대1 거절은 REJECTED 이고 계약서는 건드리지 않는다`() {
        val id = create(listOf(minsu), null)
        val before = detail(me).path("contract").path("content").asText()

        assertEquals("REJECTED", reject(minsu, id).path("status").asText())

        assertTrue(waitingIds(me).isEmpty())
        assertEquals(before, detail(me).path("contract").path("content").asText(), "파기된 맹세는 마지막 모습 그대로다")
        assertEquals(0, count("SELECT COUNT(*) FROM verifications WHERE challenge_id = ?", id))
    }

    /** 3명 판에서 서명자가 신청자 혼자 남으면(대기 0 ∧ 서명 < 2) 파기다 — G29 의 유일한 파기 조건. */
    @Test
    fun `G29 - 3명 판에서 둘 다 거절하면 서명 1명이라 REJECTED 다`() {
        val id = create(listOf(minsu, jiyeon), null)
        assertEquals("PENDING", reject(minsu, id).path("status").asText())
        assertEquals("REJECTED", reject(jiyeon, id).path("status").asText())
        assertTrue(waitingIds(me).isEmpty())
    }

    /** V18 — `challenges.reject_rule` 컬럼과 CHECK 제약이 지워졌다(엔티티도 매핑하지 않는다). */
    @Test
    fun `V18 적용 후 reject_rule 컬럼과 제약이 없다`() {
        assertEquals(
            0,
            count("SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'challenges' AND column_name = ?", "reject_rule"),
        )
        assertEquals(
            0,
            count("SELECT COUNT(*) FROM pg_constraint WHERE conname = ?", "ck_challenges_reject_rule"),
        )
        assertEquals(1, count("SELECT COUNT(*) FROM flyway_schema_history WHERE version = ? AND success", "18"))
    }

    // ─── 3. 자동 시작 — 마지막 응답이 거절이어도 ─────────────────────

    @Test
    fun `마지막 응답이 거절이어도 서명자 2명이 남으면 자동 시작한다`() {
        val id = create(listOf(minsu, jiyeon), null)
        accept(minsu, id)

        assertEquals("IN_PROGRESS", reject(jiyeon, id).path("status").asText())
        assertEquals(2, count("SELECT COUNT(*) FROM verifications WHERE challenge_id = ?", id))
        // 🔴 생성 시 3명이었으므로 2명으로 줄어도 규칙 문장이 남는다 — 앱이 SIGNED 수로는 판별할 수 없는 칸이다(G24).
        assertFalse(detail(me).path("ruleSentence").isNull, "3명으로 생성된 판은 2명이 돼도 ruleSentence 가 있다")
        assertEquals(listOf(minsu), activeCard(me, id).path("others").map { it.path("userId").asLong() })
    }

    // ─── 4. 사진 경로 = userId, 인증 현황 API 삭제 ───────────────────

    @Test
    fun `사진 경로는 userId 조각이고 인증 현황 API 는 없다`() {
        val id = create(listOf(minsu), null)
        accept(minsu, id)

        // 2명 — 본문에 규칙 문장이 없다. 키는 남고 값은 null.
        assertTrue(detail(me).path("ruleSentence").isNull)
        val v = detail(me).path("participants").first().path("verification")
        assertEquals("PENDING", v.path("status").asText())
        assertTrue(v.path("photoUrl").isNull)

        mockMvc.perform(authed(get("/api/v1/challenges/$id/verifications"), me))
            .andReturn().response.also { assertEquals(404, it.status) }
        mockMvc.perform(authed(get("/api/v1/challenges/$id/photos/$minsu"), me))
            .andReturn().response.also { assertEquals(404, it.status, "아직 인증 전 — 404") }
        mockMvc.perform(authed(get("/api/v1/challenges/$id/photos/opponent"), me))
            .andReturn().response.also { assertEquals(400, it.status, "옛 역할 경로는 400") }
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun authed(b: MockHttpServletRequestBuilder, userId: Long) =
        b.header("Authorization", "Bearer ${jwtTokenProvider.generateAccessToken(userId)}")

    private fun body(b: MockHttpServletRequestBuilder, userId: Long): JsonNode {
        val raw = mockMvc.perform(authed(b, userId)).andReturn().response.getContentAsString(Charsets.UTF_8)
        val root = mapper.readTree(raw)
        assertEquals(200, root.path("code").asInt(), "실패 응답: $raw")
        return root.path("data")
    }

    private fun getJson(userId: Long, path: String): JsonNode = body(get(path), userId)

    private fun create(invitees: List<Long>, rule: String?): Long {
        val ruleField = rule?.let { ""","rejectRule":"$it"""" }.orEmpty()
        val data = body(
            post("/api/v1/challenges").contentType(MediaType.APPLICATION_JSON).content(
                """{"opponentIds":${invitees.joinToString(",", "[", "]")},"myMission":"운동","betType":"TEXT","betContent":"치킨",""" +
                    """"challengeDate":"${KstTime.today()}","signature":$SIGNATURE_FIELD$ruleField}""",
            ),
            me,
        )
        return data.path("challengeId").asLong()
    }

    private fun accept(userId: Long, id: Long): JsonNode = body(
        post("/api/v1/challenges/$id/accept").contentType(MediaType.APPLICATION_JSON)
            .content("""{"myMission":"미션$userId","signature":$SIGNATURE_FIELD}"""),
        userId,
    )

    private fun reject(userId: Long, id: Long): JsonNode = body(post("/api/v1/challenges/$id/reject"), userId)
    private fun startNow(userId: Long, id: Long): JsonNode = body(post("/api/v1/challenges/$id/start"), userId)
    private fun forfeit(userId: Long, id: Long): JsonNode = body(post("/api/v1/challenges/$id/forfeit"), userId)
    private fun detail(userId: Long): JsonNode =
        body(get("/api/v1/challenges/${jdbcTemplate.queryForObject("SELECT MAX(id) FROM challenges", Long::class.java)}"), userId)

    private fun receivedIds(userId: Long) = getJson(userId, "/api/v1/challenges/received").path("challenges").map { it.path("challengeId").asLong() }
    private fun waitingIds(userId: Long) = getJson(userId, "/api/v1/challenges/waiting").path("challenges").map { it.path("challengeId").asLong() }
    private fun activeIds(userId: Long) = getJson(userId, "/api/v1/challenges/active").path("activeChallenges").map { it.path("challengeId").asLong() }
    private fun activeCard(userId: Long, id: Long): JsonNode =
        getJson(userId, "/api/v1/challenges/active").path("activeChallenges").single { it.path("challengeId").asLong() == id }

    private fun count(sql: String, vararg args: Any): Int = jdbcTemplate.queryForObject(sql, Int::class.java, *args)!!

    private fun newUser(kakaoId: Long, nickname: String): Long {
        val now = KstTime.now()
        return userJpaRepository.save(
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
