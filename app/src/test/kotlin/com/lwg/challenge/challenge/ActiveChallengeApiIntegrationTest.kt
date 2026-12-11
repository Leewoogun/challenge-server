package com.lwg.challenge.challenge

import com.fasterxml.jackson.databind.ObjectMapper
import com.lwg.challenge.core.auth.JwtTokenProvider
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.oneOnOne
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.PairResult
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.infra.entity.auth.UserEntity
import com.lwg.challenge.infra.entity.verification.VerificationEntity
import com.lwg.challenge.infra.jpa.auth.UserJpaRepository
import com.lwg.challenge.infra.jpa.challenge.ChallengeJpaRepository
import com.lwg.challenge.infra.jpa.challenge.ChallengeParticipantJpaRepository
import com.lwg.challenge.infra.jpa.verification.VerificationJpaRepository
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIf
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * GET /api/v1/challenges/active 통합 테스트.
 *
 * - Testcontainers Postgres + Flyway → 실제 스키마.
 * - 시나리오:
 *   1. 진행 중 챌린지 없음 → 빈 배열.
 *   2. 진행 중 챌린지 2건 — challenger/opponent 매핑, 보관기간 지난 COMPLETED/타인 챌린지 제외,
 *      deadline ASC, verification 매핑.
 *   3. 위조 토큰 → HTTP 200 + body.code=401.
 *
 * ⚠️ challenge-result 이후 **최근** 판정분은 이 목록에 한시 노출된다(계약 §2.3). 그 동작은
 * `ActiveChallengeServiceTest` 가 `Clock.fixed` 로 결정적으로 덮으므로 여기서는 다루지 않는다 —
 * 통합 테스트는 Docker 가 있어야만 돌아서 회귀 방지의 정본이 될 수 없다.
 *
 * Docker 미가용 환경에서는 전체 skip.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@EnabledIf(
    value = "com.lwg.challenge.challenge.ActiveChallengeApiIntegrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres). Docker Desktop 실행 후 재시도하세요.",
)
class ActiveChallengeApiIntegrationTest {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @Autowired
    lateinit var userRepository: UserJpaRepository

    @Autowired
    lateinit var challengeRepository: ChallengeJpaRepository

    // group-challenge-schema — 시드는 도메인 저장소로 넣는다(참가자 행까지 한 번에). 정리는 FK 순서대로.
    @Autowired
    lateinit var challengeDomainRepository: ChallengeRepository

    @Autowired
    lateinit var participantRepository: ChallengeParticipantJpaRepository

    @Autowired
    lateinit var verificationRepository: VerificationJpaRepository

    @Autowired
    lateinit var jwtTokenProvider: JwtTokenProvider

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

    @AfterEach
    fun resetState() {
        verificationRepository.deleteAll()
        participantRepository.deleteAll()
        challengeRepository.deleteAll()
        userRepository.deleteAll()
    }

    private fun newUser(kakaoId: Long, nickname: String): UserEntity {
        val now = LocalDateTime.now()
        return userRepository.save(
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

    private fun newChallenge(
        challengerId: Long,
        opponentId: Long,
        challengerMission: String,
        opponentMission: String,
        betContent: String,
        deadline: LocalDateTime,
        status: ChallengeStatus,
        result: PairResult? = null,
        completedAt: LocalDateTime? = null,
    ): Challenge {
        val now = LocalDateTime.now()
        return challengeDomainRepository.save(
            oneOnOne(
                id = null,
                challengerId = challengerId,
                opponentId = opponentId,
                challengerMission = challengerMission,
                opponentMission = opponentMission,
                betContent = betContent,
                challengeDate = LocalDate.now(),
                deadline = deadline,
                status = status,
                result = result,
                createdAt = now,
                // challenge-result 이후 `completed_at` 은 홈 목록의 노출 조건이 됐다 —
                // 판정 시각을 지정할 수 있어야 "보관 기간이 지난 결과" 를 만들 수 있다.
                completedAt = completedAt ?: if (status == ChallengeStatus.COMPLETED) now else null,
                forfeitedBy = null,
            ),
        )
    }

    private fun newVerification(
        challengeId: Long,
        userId: Long,
        status: VerificationStatus,
        photoUrl: String? = null,
    ): VerificationEntity {
        val now = LocalDateTime.now()
        return verificationRepository.save(
            VerificationEntity(
                id = null,
                challengeId = challengeId,
                userId = userId,
                status = status.name,
                photoUrl = photoUrl ?: if (status == VerificationStatus.VERIFIED) "https://e.com/p.png" else null,
                verifiedAt = if (status == VerificationStatus.VERIFIED) now else null,
                createdAt = now,
            ),
        )
    }

    private fun accessTokenFor(userId: Long): String = jwtTokenProvider.generateAccessToken(userId)

    private fun getActive(token: String?) = mockMvc.perform(
        MockMvcRequestBuilders.get("/api/v1/challenges/active")
            .apply { if (token != null) header("Authorization", "Bearer $token") },
    )

    @Test
    fun `진행 중 챌린지 없으면 빈 배열`() {
        val me = newUser(kakaoId = 9000001L, nickname = "신규유저")
        val token = accessTokenFor(me.id!!)

        getActive(token)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            .andExpect(jsonPath("$.data.activeChallenges").isArray)
            .andExpect(jsonPath("$.data.activeChallenges.length()").value(0))
    }

    @Test
    fun `challenger 와 opponent 매핑, 보관기간 지난 COMPLETED 제외, deadline ASC, verification 매핑`() {
        val me = newUser(kakaoId = 9000010L, nickname = "나")
        val minsoo = newUser(kakaoId = 9000011L, nickname = "민수")
        val jiyeon = newUser(kakaoId = 9000012L, nickname = "지연")
        val third = newUser(kakaoId = 9000013L, nickname = "타인")

        // 카드 A: 내가 opponent, deadline 더 이름. verification: 나=PENDING, 상대=VERIFIED
        val cA = newChallenge(
            challengerId = minsoo.id!!,
            opponentId = me.id!!,
            challengerMission = "책 30페이지 읽기",
            opponentMission = "오늘 운동 1시간 하기",
            betContent = "커피 사기",
            deadline = LocalDateTime.of(2026, 5, 30, 0, 0, 0),
            status = ChallengeStatus.IN_PROGRESS,
        )
        newVerification(cA.id!!, minsoo.id!!, VerificationStatus.VERIFIED)
        newVerification(cA.id!!, me.id!!, VerificationStatus.PENDING)

        // 카드 B: 내가 challenger, deadline 더 늦음. verification 없음 → 양측 PENDING
        val cB = newChallenge(
            challengerId = me.id!!,
            opponentId = jiyeon.id!!,
            challengerMission = "물 2L 마시기",
            opponentMission = "스트레칭 20분",
            betContent = "저녁 사기",
            deadline = LocalDateTime.of(2026, 6, 5, 0, 0, 0),
            status = ChallengeStatus.IN_PROGRESS,
        )

        // 제외: 내가 참여한 COMPLETED — 단 **보관 기간이 지난** 것이다.
        // challenge-result 이후 최근 판정분은 목록에 한시 노출되므로(계약 §2.3), 여기서 노리는
        // "결과 카드가 아닌 것" 을 만들려면 completed_at 이 창 밖(1년 전)이어야 한다.
        newChallenge(
            challengerId = me.id!!,
            opponentId = minsoo.id!!,
            challengerMission = "이미 끝난 미션",
            opponentMission = "이미 끝난 미션 상대",
            betContent = "이미 보상 받음",
            deadline = LocalDateTime.of(2026, 4, 1, 0, 0, 0),
            status = ChallengeStatus.COMPLETED,
            result = PairResult.CHALLENGER_WIN,
            completedAt = LocalDateTime.now().minusDays(365),
        )

        // 제외: 타인끼리 IN_PROGRESS
        newChallenge(
            challengerId = minsoo.id!!,
            opponentId = third.id!!,
            challengerMission = "타인 미션",
            opponentMission = "타인 상대 미션",
            betContent = "관계없음",
            deadline = LocalDateTime.of(2026, 5, 25, 0, 0, 0),
            status = ChallengeStatus.IN_PROGRESS,
        )

        val token = accessTokenFor(me.id!!)

        getActive(token)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.data.activeChallenges.length()").value(2))
            .andExpect(jsonPath("$.data.activeChallenges[0].challengeId").value(cA.id!!))
            .andExpect(jsonPath("$.data.activeChallenges[0].me.mission").value("오늘 운동 1시간 하기"))
            .andExpect(jsonPath("$.data.activeChallenges[0].others[0].nickname").value("민수"))
            .andExpect(jsonPath("$.data.activeChallenges[0].others[0].mission").value("책 30페이지 읽기"))
            .andExpect(jsonPath("$.data.activeChallenges[0].me.verificationStatus").value("PENDING"))
            .andExpect(jsonPath("$.data.activeChallenges[0].others[0].verificationStatus").value("VERIFIED"))
            .andExpect(jsonPath("$.data.activeChallenges[0].betContent").value("커피 사기"))
            .andExpect(jsonPath("$.data.activeChallenges[0].deadline").value("2026-05-30 00:00:00"))
            .andExpect(jsonPath("$.data.activeChallenges[1].challengeId").value(cB.id!!))
            .andExpect(jsonPath("$.data.activeChallenges[1].me.mission").value("물 2L 마시기"))
            .andExpect(jsonPath("$.data.activeChallenges[1].others[0].nickname").value("지연"))
            .andExpect(jsonPath("$.data.activeChallenges[1].others[0].mission").value("스트레칭 20분"))
            .andExpect(jsonPath("$.data.activeChallenges[1].me.verificationStatus").value("PENDING"))
            .andExpect(jsonPath("$.data.activeChallenges[1].others[0].verificationStatus").value("PENDING"))
            .andExpect(jsonPath("$.data.activeChallenges[1].betContent").value("저녁 사기"))
            .andExpect(jsonPath("$.data.activeChallenges[1].deadline").value("2026-06-05 00:00:00"))
    }

    @Test
    fun `토큰이 위조 만료 또는 없으면 HTTP 401 + body code 401`() {
        getActive(token = "not.a.valid.jwt.token")
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.UNAUTHORIZED))
    }
}
