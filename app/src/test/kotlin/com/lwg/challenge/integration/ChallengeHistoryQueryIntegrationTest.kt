package com.lwg.challenge.integration

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.oneOnOne
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.PairResult
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.infra.entity.auth.UserEntity
import com.lwg.challenge.infra.jpa.auth.UserJpaRepository
import com.lwg.challenge.core.time.KstTime
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIf
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/**
 * 보관함 귀속 월 — `LEAST(challenge_date, completed_at 의 날짜)` 를 **실제 Postgres** 에서 고정한다
 * (challenge-deadline-date 후속, 2026-11-16 사용자 결정).
 *
 * ## 왜 DB 를 타야 하는가
 *
 * 규칙이 JPQL 식(`LEAST` + `CAST … AS LocalDate`)에 있다. service 테스트의 fake 는 같은 규칙을
 * Kotlin 으로 **다시 쓴 사본**이라 JPQL 을 증명하지 못하고, smoke test 는 JPA 를 제외한다.
 * 이 파일만 그 식을 실제로 실행한다.
 *
 * ## 🔴 모든 시드가 두 축을 갈라놓는다
 *
 * `challenge_date` 와 `completed_at` 이 **같은 달이면** 식을 어느 쪽 단독으로 되돌려도 결과가
 * 같아 아무것도 증명하지 못한다. 그래서 각 테스트는 두 값이 **다른 달**에 서는 row 만 쓴다:
 *
 * | 시드 | challenge_date | completed_at | 귀속 | 단독 식으로 되돌리면 |
 * |---|---|---|---|---|
 * | 기권 | 12월 | 11월 | **11월** | `challenge_date` 단독 → 12월로 새서 깨진다 |
 * | 월말 정상 | 10/31 | 11/1 00:05 | **10월** | `completed_at` 단독 → 11월로 새서 깨진다 |
 */
@SpringBootTest
@EnabledIf(
    value = "com.lwg.challenge.integration.ChallengeHistoryQueryIntegrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class ChallengeHistoryQueryIntegrationTest {

    @Autowired
    lateinit var challengeRepository: ChallengeRepository

    @Autowired
    lateinit var userJpaRepository: UserJpaRepository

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

    private val nov = YearMonth.of(2026, 11)
    private val oct = YearMonth.of(2026, 10)
    private val dec = YearMonth.of(2026, 12)

    @BeforeEach
    fun seedUsers() {
        me = newUser(1L, "나").id!!
        friend = newUser(2L, "민수").id!!
    }

    @AfterEach
    fun resetState() {
        // group-challenge-schema — V15 이후 challenges 는 users 를 직접 참조하지 않아(참가자 행이 참조한다)
        // users 의 CASCADE 가 challenges 까지 닿지 않는다. 함께 비운다.
        jdbcTemplate.execute("TRUNCATE TABLE users, challenges CASCADE")
    }

    // ─── (a) 기권 — 기권한 날의 달 ────────────────────────────────

    @Test
    fun `기권 - 다음 달 마감을 이번 달에 기권하면 이번 달 목록에 있고 다음 달엔 없다`() {
        val forfeited = completed(
            challengeDate = LocalDate.of(2026, 12, 5),
            completedAt = LocalDateTime.of(2026, 11, 20, 14, 0),
        )

        assertEquals(listOf(forfeited), idsIn(nov))
        assertEquals(emptyList<Long>(), idsIn(dec))
    }

    // ─── (b) 월말 정상 판정 — 말일의 달 ─────────────────────────────

    @Test
    fun `월말 정상 - 말일 챌린지가 다음 달 1일 00시05분에 판정돼도 말일의 달이다`() {
        val monthEnd = completed(
            challengeDate = LocalDate.of(2026, 10, 31),
            completedAt = LocalDateTime.of(2026, 11, 1, 0, 5),
        )

        assertEquals(listOf(monthEnd), idsIn(oct))
        assertEquals(emptyList<Long>(), idsIn(nov))
    }

    @Test
    fun `월말 정상 - 서버가 꺼져 판정이 며칠 밀려도 말일의 달이다`() {
        val late = completed(
            challengeDate = LocalDate.of(2026, 10, 31),
            completedAt = LocalDateTime.of(2026, 11, 4, 0, 5),
        )

        assertEquals(listOf(late), idsIn(oct))
        assertEquals(emptyList<Long>(), idsIn(nov))
    }

    // ─── (c) 정렬 — 범위와 같은 식 ─────────────────────────────────

    @Test
    fun `정렬 - 같은 달 안에서 기권 건과 정상 건이 귀속 날짜 DESC, 동률은 id DESC 로 섞인다`() {
        // 귀속 날짜:            normalLate=11/25 · forfeitMid=11/20 · normalEarly=11/10 · forfeitTie=11/10
        // challenge_date 순이면: forfeitTie(1/15) · forfeitMid(12/5) · normalLate · normalEarly  ← 범위와 다른 축
        val normalEarly = completed(LocalDate.of(2026, 11, 10), LocalDateTime.of(2026, 11, 11, 0, 5))
        val forfeitMid = completed(LocalDate.of(2026, 12, 5), LocalDateTime.of(2026, 11, 20, 9, 0))
        val normalLate = completed(LocalDate.of(2026, 11, 25), LocalDateTime.of(2026, 11, 26, 0, 5))
        val forfeitTie = completed(LocalDate.of(2027, 1, 15), LocalDateTime.of(2026, 11, 10, 15, 0))

        assertEquals(
            listOf(normalLate, forfeitMid, forfeitTie, normalEarly),
            idsIn(nov),
            "정렬이 범위와 다른 식을 쓰면 월 표시와 목록 순서가 다른 말을 한다",
        )
    }

    // ─── firstArchivedMonth 원천 — 같은 식의 MIN ───────────────────

    @Test
    fun `가장 이른 귀속 날짜 - 기권 건이면 기권한 날이다 (마감일이 아니다)`() {
        completed(LocalDate.of(2027, 2, 5), LocalDateTime.of(2026, 11, 16, 10, 0))

        assertEquals(LocalDate.of(2026, 11, 16), challengeRepository.findEarliestArchivedDate(me))
    }

    @Test
    fun `가장 이른 귀속 날짜 - 월말 정상 건이면 말일이다 (판정일이 아니다)`() {
        completed(LocalDate.of(2026, 10, 31), LocalDateTime.of(2026, 11, 1, 0, 5))

        assertEquals(LocalDate.of(2026, 10, 31), challengeRepository.findEarliestArchivedDate(me))
    }

    @Test
    fun `가장 이른 귀속 날짜 - COMPLETED 가 없으면 null`() {
        seed(LocalDate.of(2026, 11, 20), ChallengeStatus.IN_PROGRESS, completedAt = null)

        assertNull(challengeRepository.findEarliestArchivedDate(me))
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun idsIn(month: YearMonth): List<Long> =
        challengeRepository.findCompletedHistoryByUserInMonth(
            userId = me,
            monthStart = month.atDay(1),
            nextMonthStart = month.plusMonths(1).atDay(1),
        ).map { it.id!! }

    private fun completed(challengeDate: LocalDate, completedAt: LocalDateTime): Long =
        seed(challengeDate, ChallengeStatus.COMPLETED, completedAt)

    private fun seed(challengeDate: LocalDate, status: ChallengeStatus, completedAt: LocalDateTime?): Long =
        // group-challenge-schema — 참가자 행까지 한 번에 들어가도록 도메인 저장소로 시드한다.
        challengeRepository.save(
            oneOnOne(
                id = null,
                challengerId = me,
                opponentId = friend,
                challengerMission = "시드 미션",
                opponentMission = "시드 상대 미션",
                betContent = "시드 내기",
                challengeDate = challengeDate,
                deadline = challengeDate.plusDays(1).atStartOfDay(),
                status = status,
                result = if (status == ChallengeStatus.COMPLETED) PairResult.CHALLENGER_WIN else null,
                createdAt = KstTime.now(),
                completedAt = completedAt,
                forfeitedBy = null,
            ),
        ).id!!

    private fun newUser(kakaoId: Long, nickname: String): UserEntity {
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
        )
    }
}
