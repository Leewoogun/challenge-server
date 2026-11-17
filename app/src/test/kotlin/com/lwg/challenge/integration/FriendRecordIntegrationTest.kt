package com.lwg.challenge.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lwg.challenge.core.auth.JwtTokenProvider
import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeResult
import com.lwg.challenge.domain.challenge.ChallengeStatus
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import java.time.LocalDate

/**
 * 친구 전적 2개 엔드포인트를 **실제 Postgres + HTTP** 로 왕복한다 (friend-record T-B3).
 *
 * 이 파일이 JPQL(`FriendChallengeJpaRepository`)을 실행하는 유일한 곳이다 — smoke test 는 JPA 를
 * 제외하고, 서비스 테스트의 fake 는 술어의 Kotlin 사본이라 쿼리를 증명하지 못한다.
 *
 * ## 🔴 정렬 시드는 id 순서와 `challenge_date` 순서를 **반대로** 세운다 (ADR-0014 §차등 검증)
 *
 * 먼저 만든(작은 id) 챌린지일수록 **늦은** 날짜를 준다. 정렬 키를 `challenge_date` 로 되돌리면
 * 결과가 정확히 뒤집혀 깨진다 — 두 축이 같은 순서였다면 이 테스트는 아무것도 증명하지 않는다.
 *
 * ## 🔴 시드가 두 방향을 섞는다
 *
 * 내가 challenger 인 건과 친구가 challenger 인 건을 번갈아 넣는다. 양방향 술어의 한쪽 절이 빠지면
 * 목록·스코어 둘 다에서 절반이 사라진다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@EnabledIf(
    value = "com.lwg.challenge.integration.FriendRecordIntegrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class FriendRecordIntegrationTest {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var userJpaRepository: UserJpaRepository

    @Autowired
    lateinit var friendshipJpaRepository: FriendshipJpaRepository

    @Autowired
    // group-challenge-schema — 시드는 도메인 저장소로 넣는다(참가자 행까지 한 번에).
    lateinit var challengeRepository: ChallengeRepository

    @Autowired
    lateinit var jwtTokenProvider: JwtTokenProvider

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    companion object {
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("challenge_test")
            .withUsername("test")
            .withPassword("test")

        @JvmStatic
        fun isDockerAvailable(): Boolean =
            runCatching { DockerClientFactory.instance().isDockerAvailable }.getOrDefault(false)

        @BeforeAll
        @JvmStatic
        fun startInfra() {
            if (!postgres.isRunning) postgres.start()
        }

        @AfterAll
        @JvmStatic
        fun stopInfra() {
            if (postgres.isRunning) postgres.stop()
        }

        @DynamicPropertySource
        @JvmStatic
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

    private var me: Long = 0
    private var friend: Long = 0
    private var other: Long = 0

    @BeforeEach
    fun seed() {
        me = newUser(1L, "나").id!!
        friend = newUser(2L, "수아").id!!
        other = newUser(3L, "다른 친구").id!!
        friendship(friend, me, FriendshipStatus.ACCEPTED)
        friendship(me, other, FriendshipStatus.ACCEPTED)
    }

    @AfterEach
    fun resetState() {
        // group-challenge-schema — V15 이후 challenges 는 users 를 직접 참조하지 않아(참가자 행이 참조한다)
        // users 의 CASCADE 가 challenges 까지 닿지 않는다. 함께 비운다.
        jdbcTemplate.execute("TRUNCATE TABLE users, challenges CASCADE")
    }

    // ─── §2 목록 — id DESC · 포함 경계 · 끝 신호 ─────────────────────

    @Test
    fun `목록 - id DESC 이고 challenge_date 순이 아니다, 페이지를 넘겨도 누락 중복이 없다`() {
        // id 오름차순으로 만들되 날짜는 내림차순 — 두 축을 반대로 세운다. 방향도 번갈아 넣는다.
        val ids = (0 until 5).map { i ->
            val mine = i % 2 == 0
            completed(
                challenger = if (mine) me else friend,
                opponent = if (mine) friend else me,
                date = LocalDate.of(2026, 11, 30).minusDays(i.toLong()),
                result = ChallengeResult.DRAW,
            )
        }
        // 다른 친구와의 건·진행 중 건은 목록에 들어오지 않는다
        completed(challenger = me, opponent = other, date = LocalDate.of(2026, 11, 1), result = ChallengeResult.DRAW)
        seedChallenge(me, friend, LocalDate.of(2026, 12, 1), ChallengeStatus.IN_PROGRESS, result = null)

        val first = dataOf(challengesOf(friend, size = 2))
        assertEquals(listOf(ids[4], ids[3]), idList(first))
        assertEquals(ids[2], first.path("nextChallengeId").asLong(), "다음 페이지 첫 항목의 id 여야 한다")
        assertFalse(first.path("isPageEnd").asBoolean())

        val second = dataOf(challengesOf(friend, size = 2, next = first.path("nextChallengeId").asLong()))
        assertEquals(listOf(ids[2], ids[1]), idList(second), "포함 경계 — nextChallengeId 행 자신이 이 페이지 첫 행")

        val third = dataOf(challengesOf(friend, size = 2, next = second.path("nextChallengeId").asLong()))
        assertEquals(listOf(ids[0]), idList(third))
        assertTrue(third.path("isPageEnd").asBoolean())
        assertTrue(third.has("nextChallengeId") && third.path("nextChallengeId").isNull, "끝이면 키는 남고 값이 null")

        listOf(first, second, third).forEach {
            assertEquals(it.path("nextChallengeId").isNull, it.path("isPageEnd").asBoolean(), "끝 신호 두 개가 어긋났다")
        }
    }

    // ─── §1 스코어 — 양방향 · 불변식 ────────────────────────────────

    @Test
    fun `스코어 - 양방향 시드가 내 관점으로 집계되고 4값 합이 목록 전체 건수와 같다`() {
        var day = 0L
        fun d() = LocalDate.of(2026, 9, 1).plusDays(day++)
        completed(me, friend, d(), ChallengeResult.CHALLENGER_WIN) // 내 승
        completed(friend, me, d(), ChallengeResult.OPPONENT_WIN) // 내 승
        completed(friend, me, d(), ChallengeResult.CHALLENGER_WIN) // 친구 승
        completed(me, friend, d(), ChallengeResult.DRAW)
        completed(friend, me, d(), ChallengeResult.BOTH_LOSE)
        completed(me, friend, d(), ChallengeResult.BOTH_LOSE)
        // 기권 건 — COMPLETED + result 라 그대로 센다 (내가 기권 → 친구 승)
        val forfeit = completed(me, friend, d(), ChallengeResult.OPPONENT_WIN)
        jdbcTemplate.update("UPDATE challenge_participants SET forfeited = TRUE WHERE challenge_id = ? AND user_id = ?", forfeit, me)
        // 세지 않는 것들
        seedChallenge(me, friend, d(), ChallengeStatus.REJECTED, result = null)
        seedChallenge(friend, me, d(), ChallengeStatus.EXPIRED, result = null)
        completed(me, other, d(), ChallengeResult.CHALLENGER_WIN)

        val score = dataOf(recordOf(friend)).path("score")
        assertEquals(2, score.path("myWins").asInt())
        assertEquals(2, score.path("friendWins").asInt())
        assertEquals(1, score.path("draws").asInt())
        assertEquals(2, score.path("bothLose").asInt())

        val total = drainAll(friend)
        assertEquals(7, total)
        assertEquals(
            total,
            score.path("myWins").asInt() + score.path("friendWins").asInt() +
                score.path("draws").asInt() + score.path("bothLose").asInt(),
            "🔴 스코어 4값 합 != 목록 전체 건수",
        )
    }

    @Test
    fun `스코어 - 친구 쪽에서 보면 승패가 뒤집힌다`() {
        completed(me, friend, LocalDate.of(2026, 9, 1), ChallengeResult.CHALLENGER_WIN)
        completed(friend, me, LocalDate.of(2026, 9, 2), ChallengeResult.OPPONENT_WIN)
        completed(friend, me, LocalDate.of(2026, 9, 3), ChallengeResult.CHALLENGER_WIN)

        val mine = dataOf(recordOf(friend, asUser = me)).path("score")
        val theirs = dataOf(recordOf(me, asUser = friend)).path("score")

        assertEquals(2, mine.path("myWins").asInt())
        assertEquals(1, mine.path("friendWins").asInt())
        assertEquals(mine.path("myWins").asInt(), theirs.path("friendWins").asInt())
        assertEquals(mine.path("friendWins").asInt(), theirs.path("myWins").asInt())
    }

    // ─── §1 진행 중 ──────────────────────────────────────────────

    @Test
    fun `진행 중 - 마감 안 지난 PENDING 과 IN_PROGRESS 만, deadline ASC, 방향과 미션 null`() {
        val today = KstTime.now().toLocalDate()
        val inProgress = seedChallenge(me, friend, today.plusDays(3), ChallengeStatus.IN_PROGRESS, result = null)
        val received = seedChallenge(friend, me, today.plusDays(1), ChallengeStatus.PENDING, result = null, opponentMission = null)
        // 마감 지난 PENDING — DB 에는 PENDING 그대로 남아 있다 (lazy expiry)
        seedChallenge(me, friend, today.minusDays(2), ChallengeStatus.PENDING, result = null, opponentMission = null)
        seedChallenge(me, friend, today.plusDays(5), ChallengeStatus.REJECTED, result = null)
        completed(me, friend, today.minusDays(5), ChallengeResult.DRAW)

        val ongoing = dataOf(recordOf(friend)).path("ongoing")

        assertEquals(listOf(received, inProgress), ongoing.map { it.path("challengeId").asLong() })
        val first = ongoing[0]
        assertEquals("PENDING", first.path("status").asText())
        assertFalse(first.path("sentByMe").asBoolean())
        assertTrue(first.has("myMission") && first.path("myMission").isNull, "받은 PENDING 은 내 미션이 null")
        assertTrue(ongoing[1].path("sentByMe").asBoolean())
        // ADR-0010 — T 구분자 없는 KST 평문
        assertEquals("${today.plusDays(2)} 00:00:00", first.path("deadline").asText())
    }

    // ─── 접근 규칙 ───────────────────────────────────────────────

    @Test
    fun `접근 - 친구 아님 없음 숫자 아님 나 자신은 HTTP 200 + 705 같은 문구`() {
        val stranger = newUser(9L, "남").id!!
        val targets = listOf("$stranger", "999999", "abc", "$me")

        targets.forEach { t ->
            listOf("/api/v1/friends/$t/record", "/api/v1/friends/$t/challenges").forEach { path ->
                val root = perform(path, me, emptyMap())
                assertTrue(root.path("error").asBoolean(), path)
                assertEquals(705, root.path("code").asInt(), path)
                assertEquals("친구를 찾을 수 없어요", root.path("message").asText(), path)
            }
        }
    }

    @Test
    fun `목록 파라미터 - size 범위 밖 숫자 아님 커서 숫자 아님은 700`() {
        listOf(mapOf("size" to "0"), mapOf("size" to "51"), mapOf("size" to "x"), mapOf("nextChallengeId" to "x"))
            .forEach { params ->
                val root = perform("/api/v1/friends/$friend/challenges", me, params)
                assertEquals(700, root.path("code").asInt(), "$params")
            }
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun drainAll(friendId: Long): Int {
        var count = 0
        var next: Long? = null
        do {
            val data = dataOf(challengesOf(friendId, size = 2, next = next))
            count += data.path("challenges").size()
            next = if (data.path("nextChallengeId").isNull) null else data.path("nextChallengeId").asLong()
        } while (!data.path("isPageEnd").asBoolean())
        return count
    }

    private fun idList(data: JsonNode): List<Long> = data.path("challenges").map { it.path("challengeId").asLong() }

    private fun dataOf(root: JsonNode): JsonNode {
        assertFalse(root.path("error").asBoolean(), "error 응답: $root")
        return root.path("data")
    }

    private fun recordOf(friendId: Long, asUser: Long = me): JsonNode =
        perform("/api/v1/friends/$friendId/record", asUser, emptyMap())

    private fun challengesOf(friendId: Long, size: Int, next: Long? = null): JsonNode =
        perform(
            "/api/v1/friends/$friendId/challenges",
            me,
            buildMap {
                put("size", "$size")
                if (next != null) put("nextChallengeId", "$next")
            },
        )

    private fun perform(path: String, asUser: Long, params: Map<String, String>): JsonNode {
        val body = mockMvc.perform(
            MockMvcRequestBuilders.get(path)
                .header("Authorization", "Bearer ${jwtTokenProvider.generateAccessToken(asUser)}")
                .apply { params.forEach { (k, v) -> param(k, v) } },
        )
            .andExpect(status().isOk)
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        return objectMapper.readTree(body)
    }

    private fun completed(challenger: Long, opponent: Long, date: LocalDate, result: ChallengeResult): Long =
        seedChallenge(challenger, opponent, date, ChallengeStatus.COMPLETED, result)

    private fun seedChallenge(
        challenger: Long,
        opponent: Long,
        date: LocalDate,
        status: ChallengeStatus,
        result: ChallengeResult?,
        opponentMission: String? = "상대 미션",
    ): Long = challengeRepository.save(
        Challenge(
            id = null,
            challengerId = challenger,
            opponentId = opponent,
            challengerMission = "신청자 미션",
            opponentMission = opponentMission,
            betContent = "커피",
            challengeDate = date,
            deadline = date.plusDays(1).atStartOfDay(),
            status = status,
            result = result,
            createdAt = KstTime.now(),
            completedAt = if (status == ChallengeStatus.COMPLETED) date.plusDays(1).atTime(0, 5) else null,
            forfeitedBy = null,
        ),
    ).id!!

    private fun friendship(requester: Long, receiver: Long, status: FriendshipStatus) {
        val now = KstTime.now()
        friendshipJpaRepository.save(
            FriendshipEntity(
                id = null,
                requesterId = requester,
                receiverId = receiver,
                status = status.name,
                createdAt = now,
                acceptedAt = if (status == FriendshipStatus.ACCEPTED) now else null,
            ),
        )
    }

    private fun newUser(kakaoId: Long, nickname: String, status: UserStatus = UserStatus.ACTIVE): UserEntity {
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
                status = status.name,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }
}
