package com.lwg.challenge.service.challenge

import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.Participant
import com.lwg.challenge.domain.challenge.ParticipantRole
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.domain.notification.NotificationType
import com.lwg.challenge.domain.verification.Verification
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.service.notification.ChallengeNotificationEvent
import com.lwg.challenge.service.point.FakePointRepository
import com.lwg.challenge.service.point.PointService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.common.exception.BusinessException
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 그룹 기권(G4·G16·Q4)과 그룹 판정(G1·G5) — group-challenge T-B2·T-B4.
 *
 * 1:1 경로는 [ChallengeForfeitServiceTest] · [ChallengeJudgementServiceTest] 가 그대로 지킨다.
 */
class GroupForfeitAndJudgementTest {

    private val challenges = FakeChallenges()
    private val verifications = FakeVerifications()
    private val userRecords = FakeUserRecords()
    private val events = object : ApplicationEventPublisher {
        val published = mutableListOf<ChallengeNotificationEvent>()
        override fun publishEvent(event: Any) {
            if (event is ChallengeNotificationEvent) published += event
        }
    }

    private val clock = Clock.fixed(Instant.parse("2026-08-24T05:00:00Z"), KstTime.ZONE)
    private val points = FakePointRepository()
    private val judgement = ChallengeJudgementService(challenges, verifications, userRecords, clock, PointService(points))
    private val forfeit = ChallengeForfeitService(challenges, verifications, judgement, events, clock)

    private val id = 7L
    private val a = 1L // 신청자
    private val b = 2L
    private val c = 3L
    private val rejected = 4L

    /** 신청자 a + b + c 서명, [rejected] 는 거절 — 진행 중 3명 판. */
    private fun seedGroup(extraSigned: List<Long> = emptyList()) {
        fun signed(userId: Long, role: ParticipantRole = ParticipantRole.OPPONENT) = Participant(
            userId = userId, role = role, mission = "m$userId", signatureData = "s", signedAt = LocalDateTime.of(2026, 8, 24, 9, 0),
            rejected = false, outcome = null, forfeited = false,
        )
        challenges.put(
            Challenge(
                id = id,
                participants = listOf(signed(a, ParticipantRole.CHALLENGER), signed(b), signed(c)) +
                    extraSigned.map { signed(it) } +
                    Participant.invited(rejected).copy(rejected = true),
                bet = Bet.Text("치킨"),
                challengeDate = LocalDate.of(2026, 8, 24),
                deadline = LocalDateTime.of(2026, 8, 25, 0, 0),
                status = ChallengeStatus.IN_PROGRESS,
                createdAt = LocalDateTime.of(2026, 8, 24, 9, 0),
                completedAt = null,
            ),
        )
        (listOf(a, b, c) + extraSigned).forEach { seedVerification(it, VerificationStatus.PENDING) }
    }

    private fun seedVerification(userId: Long, status: VerificationStatus) {
        val existing = verifications.all().firstOrNull { it.userId == userId }
        verifications.save(
            Verification(
                id = existing?.id,
                challengeId = id,
                userId = userId,
                status = status,
                photoUrl = if (status == VerificationStatus.VERIFIED) "$id/$userId/p.jpg" else null,
                verifiedAt = if (status == VerificationStatus.VERIFIED) LocalDateTime.of(2026, 8, 24, 12, 0) else null,
                createdAt = LocalDateTime.of(2026, 8, 24, 9, 5),
            ),
        )
    }

    private fun stored() = challenges.findById(id)!!
    private fun outcomeOf(userId: Long) = stored().participantOf(userId)!!.outcome

    // ─── 기권 (G4) ───────────────────────────────────────────────

    @Test
    fun `남은 사람이 2명 이상이면 기권자만 LOSE 로 확정되고 챌린지는 계속된다`() {
        seedGroup()

        val view = forfeit.forfeit(b, id)

        assertEquals(ChallengeStatus.IN_PROGRESS, view.status)
        assertEquals(Outcome.LOSE, view.myResult)
        assertNull(view.completedAt)
        assertEquals(Outcome.LOSE, outcomeOf(b))
        assertNull(outcomeOf(a), "남은 사람의 결과는 아직 정해지지 않았다 — 마감 전 인증으로 바뀔 수 있다")
        assertNull(outcomeOf(c))
        // Q4 — 전적은 챌린지가 끝날 때 한 번에 쓴다.
        assertTrue(userRecords.all().isEmpty(), "진행 중 그룹 기권은 전적을 아직 쓰지 않는다")
    }

    // ─── 마감 경계 (challenge-detail-ux D2) — 남은 사람 2명+ 그룹 ─────────

    private fun forfeitAt(instant: String): ChallengeForfeitService {
        val at = Clock.fixed(Instant.parse(instant), KstTime.ZONE)
        return ChallengeForfeitService(
            challenges, verifications, ChallengeJudgementService(challenges, verifications, userRecords, at, PointService(points)), events, at,
        )
    }

    @Test
    fun `그룹 - 마감 1초 전에는 기권할 수 있다`() {
        seedGroup()

        val view = forfeitAt("2026-08-24T14:59:59Z").forfeit(b, id)

        assertEquals(ChallengeStatus.IN_PROGRESS, view.status)
        assertEquals(Outcome.LOSE, outcomeOf(b))
    }

    @Test
    fun `그룹 - 마감 정각과 그 이후에는 705 로 거부되고 기권자 기록이 남지 않는다`() {
        seedGroup()

        listOf("2026-08-24T15:00:00Z", "2026-08-24T15:05:00Z").forEach { at ->
            val e = assertThrows<BusinessException>("at=$at") { forfeitAt(at).forfeit(b, id) }
            assertEquals(ResponseCode.ONE_BUTTON_DIALOG_ERROR, e.code, "at=$at")
            assertEquals(ChallengeForfeitService.MSG_DEADLINE_PASSED, e.message, "at=$at")
            assertEquals(false, stored().participantOf(b)!!.forfeited, "at=$at")
            assertNull(outcomeOf(b), "at=$at")
            assertTrue(events.published.isEmpty(), "at=$at")
        }
    }

    @Test
    fun `기권 알림은 기권자와 거절자를 뺀 서명자 전원에게 간다 (G11)`() {
        seedGroup()

        forfeit.forfeit(b, id)

        assertEquals(setOf(a, c), events.published.map { it.recipientId }.toSet())
        assertTrue(events.published.all { it.type == NotificationType.CHALLENGE_FORFEITED && it.actorId == b && it.group == null })
    }

    @Test
    fun `두 번째 기권으로 남은 사람이 1명이 되면 그 사람이 인증과 무관하게 즉시 이기고 끝난다`() {
        seedGroup()
        forfeit.forfeit(b, id)

        val view = forfeit.forfeit(c, id)

        assertEquals(ChallengeStatus.COMPLETED, view.status)
        assertNotNull(view.completedAt)
        assertEquals(Outcome.WIN, outcomeOf(a), "a 는 미인증이지만 남은 1명이다 (G4)")
        assertEquals(Outcome.LOSE, outcomeOf(b))
        assertEquals(Outcome.LOSE, outcomeOf(c))
        assertNull(outcomeOf(rejected), "거절자는 당사자가 아니다")
        // G5 — 참가자별 정확히 1건. 먼저 기권한 b 도 여기서 한 번만 쌓인다.
        assertEquals(setOf(a, b, c), userRecords.all().map { it.userId }.toSet())
        assertTrue(userRecords.all().all { it.totalChallenges == 1 }, "전적은 참가자당 1건 — ${userRecords.all()}")
        assertEquals(1, userRecords.findByUserId(a)!!.wins)
        assertEquals(1, userRecords.findByUserId(b)!!.losses)
    }

    @Test
    fun `이미 기권한 사람은 다시 기권할 수 없다`() {
        seedGroup()
        forfeit.forfeit(b, id)

        val e = assertThrows<OneButtonDialogException> { forfeit.forfeit(b, id) }
        assertEquals(ChallengeForfeitService.MSG_ALREADY_FORFEITED, e.message)
    }

    @Test
    fun `거절한 사람은 기권할 수 없다 — 당사자가 아니다`() {
        seedGroup()

        val e = assertThrows<SnackbarException> { forfeit.forfeit(rejected, id) }
        assertEquals(ChallengeForfeitService.MSG_NOT_MINE, e.message)
    }

    // ─── 판정 (G1·G16) ───────────────────────────────────────────

    @Test
    fun `G1 - 인증한 사람 전원 승, 못 한 사람 패, 미인증은 FAILED 로 내려간다`() {
        seedGroup()
        seedVerification(a, VerificationStatus.VERIFIED)
        seedVerification(b, VerificationStatus.VERIFIED)

        assertTrue(judgement.judge(id))

        assertEquals(ChallengeStatus.COMPLETED, stored().status)
        assertEquals(listOf(Outcome.WIN, Outcome.WIN, Outcome.LOSE), listOf(a, b, c).map { outcomeOf(it) })
        assertEquals(VerificationStatus.FAILED, verifications.all().single { it.userId == c }.status)
        assertEquals(listOf(1, 1, 0), listOf(a, b, c).map { userRecords.findByUserId(it)!!.wins })
        assertNull(userRecords.findByUserId(rejected), "거절자는 전적이 없다")
    }

    @Test
    fun `G16 - 기권자를 빼고 남은 전원 인증이면 무승부, 기권자는 패`() {
        seedGroup()
        forfeit.forfeit(c, id)
        seedVerification(a, VerificationStatus.VERIFIED)
        seedVerification(b, VerificationStatus.VERIFIED)

        assertTrue(judgement.judge(id))

        assertEquals(listOf(Outcome.DRAW, Outcome.DRAW, Outcome.LOSE), listOf(a, b, c).map { outcomeOf(it) })
        assertEquals(1, userRecords.findByUserId(c)!!.losses)
        assertEquals(1, userRecords.findByUserId(c)!!.totalChallenges, "기권 시점에 안 쓰고 여기서 한 번 쓴다")
    }

    @Test
    fun `G16 - 기권자를 빼고 남은 전원 미인증이면 전원 패`() {
        seedGroup()
        forfeit.forfeit(c, id)

        assertTrue(judgement.judge(id))

        assertEquals(listOf(Outcome.BOTH_LOSE, Outcome.BOTH_LOSE, Outcome.LOSE), listOf(a, b, c).map { outcomeOf(it) })
    }

    @Test
    fun `판정은 멱등이다 — 두 번째 호출은 아무것도 하지 않는다`() {
        seedGroup()
        assertTrue(judgement.judge(id))
        val before = userRecords.all()

        assertEquals(false, judgement.judge(id))
        assertEquals(before, userRecords.all())
    }
}
