package com.lwg.challenge.service.point

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.Participant
import com.lwg.challenge.domain.challenge.ParticipantRole
import com.lwg.challenge.domain.point.PointPolicy
import com.lwg.challenge.domain.point.PointReason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * [PointService] 단위 (point-bet 계획 §8-2) — 원장에 무엇을 어떤 순서로 쓰는가.
 *
 * ⚠️ `MANDATORY` 전파는 Spring 프록시에서만 동작하므로 여기서는 검증되지 않는다(통합 테스트 몫).
 */
class PointServiceTest {

    private val at = LocalDateTime.of(2026, 12, 1, 10, 0)
    private val points = FakePointRepository()
    private val service = PointService(points)

    @Test
    fun `lockStake - 잔액이 충분하면 차감하고 BET_LOCK 음수 1행`() {
        points.setBalance(1L, 10_000)

        assertTrue(service.lockStake(7L, Bet.Point(3_000), 1L, at))

        assertEquals(7_000, points.balanceOf(1L))
        val entry = points.ledger.single()
        assertEquals(PointReason.BET_LOCK, entry.reason)
        assertEquals(-3_000, entry.amount)
        assertEquals(7L, entry.challengeId)
    }

    @Test
    fun `lockStake - 잔액 부족이면 false 이고 아무것도 쓰지 않는다`() {
        points.setBalance(1L, 2_999)

        assertFalse(service.lockStake(7L, Bet.Point(3_000), 1L, at))

        assertEquals(2_999, points.balanceOf(1L))
        assertTrue(points.ledger.isEmpty())
    }

    @Test
    fun `lockStake - 잔액과 같은 금액은 걸 수 있다 (0 이 된다)`() {
        points.setBalance(1L, 3_000)

        assertTrue(service.lockStake(7L, Bet.Point(3_000), 1L, at))
        assertEquals(0, points.balanceOf(1L))
    }

    @Test
    fun `refundSigned - POINT 챌린지 서명자 전원에게 betPoint 환불, userId 오름차순, 미서명자 0`() {
        listOf(1L, 2L, 3L, 4L).forEach { points.setBalance(it, 0) }
        // 신청자 3, 서명 1, 대기 2, 서명 4 — 문서 순서가 userId 순서와 다르다.
        val c = challenge(
            id = 10L,
            bet = Bet.Point(500),
            participants = listOf(signed(3L, ParticipantRole.CHALLENGER), signed(1L), waiting(2L), signed(4L)),
            status = ChallengeStatus.PENDING,
        )

        service.refundSigned(listOf(c), at)

        assertEquals(listOf(1L, 3L, 4L), points.calls.map { it.userId }, "잠금 순서 — userId 오름차순")
        assertTrue(points.ledger.all { it.reason == PointReason.BET_REFUND && it.amount == 500L && it.challengeId == 10L })
        assertEquals(0, points.balanceOf(2L), "서명 안 한 사람은 묶인 게 없다")
    }

    @Test
    fun `refundSigned - 여러 챌린지는 userId 다음 challengeId 오름차순`() {
        listOf(1L, 2L).forEach { points.setBalance(it, 0) }
        val c20 = challenge(20L, Bet.Point(1), listOf(signed(2L, ParticipantRole.CHALLENGER), signed(1L)), ChallengeStatus.PENDING)
        val c10 = challenge(10L, Bet.Point(1), listOf(signed(2L, ParticipantRole.CHALLENGER), signed(1L)), ChallengeStatus.PENDING)

        service.refundSigned(listOf(c20, c10), at)

        assertEquals(
            listOf(1L to 10L, 1L to 20L, 2L to 10L, 2L to 20L),
            points.calls.map { it.userId to it.challengeId },
        )
    }

    @Test
    fun `refundSigned - TEXT 는 아무것도 하지 않는다`() {
        val c = challenge(10L, Bet.Text("치킨"), listOf(signed(1L, ParticipantRole.CHALLENGER), signed(2L)), ChallengeStatus.PENDING)

        service.refundSigned(listOf(c), at)

        assertTrue(points.calls.isEmpty())
    }

    @Test
    fun `refund 금액은 lock 금액의 부호 반대다`() {
        points.setBalance(1L, 1_000)
        service.lockStake(10L, Bet.Point(700), 1L, at)
        val c = challenge(10L, Bet.Point(700), listOf(signed(1L, ParticipantRole.CHALLENGER), waiting(2L)), ChallengeStatus.PENDING)

        service.refundSigned(listOf(c), at)

        val (lock, refund) = points.findLedgerByChallenge(10L)
        assertEquals(-lock.amount, refund.amount)
        assertEquals(1_000, points.balanceOf(1L))
    }

    @Test
    fun `settle - 받는 사람에게만 BET_PAYOUT, SIGNED 전원 payout, burned 0, 미서명자 payout null`() {
        listOf(1L, 2L, 3L).forEach { points.setBalance(it, 0) }
        val c = challenge(
            id = 10L,
            bet = Bet.Point(1_000),
            participants = listOf(
                signed(3L, ParticipantRole.CHALLENGER, Outcome.WIN),
                signed(1L, outcome = Outcome.LOSE),
                signed(2L, outcome = Outcome.WIN),
                rejected(4L),
            ),
            status = ChallengeStatus.COMPLETED,
        )

        val settled = service.settle(c, at)

        assertEquals(listOf(1_500L, 0L, 1_500L, null), settled.participants.map { it.payout })
        assertEquals(0L, settled.burnedPoint)
        assertEquals(listOf(2L, 3L), points.calls.map { it.userId }, "지급액 > 0 만, userId 오름차순")
        assertTrue(points.ledger.all { it.reason == PointReason.BET_PAYOUT && it.amount == 1_500L })
        assertEquals(settled.pot, settled.signed.sumOf { it.payout!! } + settled.burnedPoint!!)
    }

    @Test
    fun `settle - 받는 사람이 없으면 원장 0 이고 판돈 전체가 burned, payout 전원 0`() {
        val c = challenge(
            id = 10L,
            bet = Bet.Point(1_000),
            participants = listOf(
                signed(1L, ParticipantRole.CHALLENGER, Outcome.BOTH_LOSE),
                signed(2L, outcome = Outcome.BOTH_LOSE),
            ),
            status = ChallengeStatus.COMPLETED,
        )

        val settled = service.settle(c, at)

        assertTrue(points.calls.isEmpty())
        assertEquals(listOf(0L, 0L), settled.participants.map { it.payout })
        assertEquals(2_000L, settled.burnedPoint)
    }

    @Test
    fun `settle - TEXT 는 같은 객체를 그대로 돌려준다`() {
        val c = challenge(
            10L, Bet.Text("치킨"),
            listOf(signed(1L, ParticipantRole.CHALLENGER, Outcome.WIN), signed(2L, outcome = Outcome.LOSE)),
            ChallengeStatus.COMPLETED,
        )

        assertSame(c, service.settle(c, at))
        assertTrue(points.calls.isEmpty())
    }

    @Test
    fun `settle - COMPLETED 가 아니면 던진다`() {
        val c = challenge(10L, Bet.Point(1), listOf(signed(1L, ParticipantRole.CHALLENGER), signed(2L)), ChallengeStatus.IN_PROGRESS)

        assertThrows<IllegalStateException> { service.settle(c, at) }
    }

    @Test
    fun `grantSignup - 1,000,000 SIGNUP_GRANT 1행, 두 번째는 유니크 위반`() {
        points.setBalance(1L, 0)

        service.grantSignup(1L, at)

        assertEquals(PointPolicy.SIGNUP_GRANT_AMOUNT, points.balanceOf(1L))
        val entry = points.ledger.single()
        assertEquals(PointReason.SIGNUP_GRANT, entry.reason)
        assertNull(entry.challengeId)
        assertThrows<IllegalStateException> { service.grantSignup(1L, at) }
    }

    // ─── fixtures ────────────────────────────────────────────────

    private fun signed(userId: Long, role: ParticipantRole = ParticipantRole.OPPONENT, outcome: Outcome? = null) = Participant(
        userId = userId, role = role, mission = "m$userId", signatureData = "s", signedAt = at,
        rejected = false, outcome = outcome, forfeited = false,
    )

    private fun waiting(userId: Long) = Participant.invited(userId)

    private fun rejected(userId: Long) = Participant.invited(userId).copy(rejected = true)

    private fun challenge(id: Long, bet: Bet, participants: List<Participant>, status: ChallengeStatus) = Challenge(
        id = id,
        participants = participants,
        bet = bet,
        challengeDate = LocalDate.of(2026, 12, 1),
        deadline = LocalDateTime.of(2026, 12, 2, 0, 0),
        status = status,
        createdAt = at,
        completedAt = if (status == ChallengeStatus.COMPLETED) at else null,
    )
}
