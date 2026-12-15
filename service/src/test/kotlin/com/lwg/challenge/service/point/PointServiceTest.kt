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
 * [PointService] 단위 (point-bet 계획 §8-2 · point-ledger L4·L5) — 원장에 무엇을 어떤 순서로 쓰는가.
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
    fun `settle - 서명자 전원 BET_RELEASE 먼저(userId 오름차순), 그다음 쌍마다 BET_TRANSFER 두 줄, 미서명자 payout null`() {
        listOf(1L, 2L, 3L).forEach { points.setBalance(it, 0) }
        // 문서 순서 3(신청자, WIN) → 1(LOSE) → 2(WIN) → 4(거절). 낸 사람 1 의 1,000 을 3·2 가 500 씩.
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
        assertEquals(
            listOf(
                FakePointRepository.Call(1L, 10L, PointReason.BET_RELEASE, 1_000),
                FakePointRepository.Call(2L, 10L, PointReason.BET_RELEASE, 1_000),
                FakePointRepository.Call(3L, 10L, PointReason.BET_RELEASE, 1_000),
                FakePointRepository.Call(3L, 10L, PointReason.BET_TRANSFER, 500, counterpartyUserId = 1L),
                FakePointRepository.Call(1L, 10L, PointReason.BET_TRANSFER, -500, counterpartyUserId = 3L),
                FakePointRepository.Call(2L, 10L, PointReason.BET_TRANSFER, 500, counterpartyUserId = 1L),
                FakePointRepository.Call(1L, 10L, PointReason.BET_TRANSFER, -500, counterpartyUserId = 2L),
            ),
            points.calls,
            "잠금 순서 — RELEASE 가 userId 오름차순으로 먼저(낸 사람도 몫이 돌아온 뒤 빠진다)",
        )
        // 잔액 0 에서 시작해도 낸 사람의 −500 두 번이 음수 없이 통과했다(RELEASE 먼저).
        assertEquals(mapOf(1L to 0L, 2L to 1_500L, 3L to 1_500L), (1L..3L).associateWith { points.balanceOf(it)!! })
        assertSettlementInvariants(settled)
    }

    @Test
    fun `settle - 전원 실패도 소멸 없이 각자 자기 몫 BET_RELEASE, 흐름 0, payout = betPoint`() {
        listOf(1L, 2L).forEach { points.setBalance(it, 0) }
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

        assertEquals(listOf(PointReason.BET_RELEASE, PointReason.BET_RELEASE), points.ledger.map { it.reason })
        assertEquals(listOf(1_000L, 1_000L), settled.participants.map { it.payout })
        assertEquals(1_000L, points.balanceOf(1L))
        assertSettlementInvariants(settled)
    }

    @Test
    fun `settle - 기권 + 남은 사람 전원 실패면 기권하지 않은 사람 전원이 기권자 몫을 나눈다`() {
        listOf(1L, 2L, 3L).forEach { points.setBalance(it, 0) }
        val c = challenge(
            id = 10L,
            bet = Bet.Point(1_001),
            participants = listOf(
                signed(1L, ParticipantRole.CHALLENGER, Outcome.BOTH_LOSE),
                signed(2L, outcome = Outcome.LOSE).copy(forfeited = true),
                signed(3L, outcome = Outcome.BOTH_LOSE),
            ),
            status = ChallengeStatus.COMPLETED,
        )

        val settled = service.settle(c, at)

        // 2 의 1,001 → 1 에 501(나머지 1 = 문서 순서 첫 받는 사람), 3 에 500.
        assertEquals(listOf(1_502L, 0L, 1_501L), settled.participants.map { it.payout })
        assertEquals(
            listOf("1←2:501", "2→1:-501", "3←2:500", "2→3:-500"),
            points.ledger.filter { it.reason == PointReason.BET_TRANSFER }.map {
                if (it.amount > 0) "${it.userId}←${it.counterpartyUserId}:${it.amount}" else "${it.userId}→${it.counterpartyUserId}:${it.amount}"
            },
        )
        assertSettlementInvariants(settled)
    }

    @Test
    fun `settle - 재실행은 원장 유니크가 막는다 (멱등 2차 안전망)`() {
        listOf(1L, 2L).forEach { points.setBalance(it, 0) }
        val c = challenge(
            10L, Bet.Point(1_000),
            listOf(signed(1L, ParticipantRole.CHALLENGER, Outcome.WIN), signed(2L, outcome = Outcome.LOSE)),
            ChallengeStatus.COMPLETED,
        )
        service.settle(c, at)

        assertThrows<IllegalStateException> { service.settle(c, at) }
    }

    // ─── L19 — 잔액이 음수인 서명자가 있어도 판정은 실패하지 않는다 ─────────

    @Test
    fun `settle L19 - 음수 잔액(−30,000) 낸 사람도 판정이 성공하고, 흐름 먼저 해제 나중이라 0 이상→음수 행이 없다`() {
        // 1 = SETTLE 로 −30,000 이 된 사람(진행 판 20,000 묶임), 2 = 이긴 사람.
        points.setBalance(1L, -30_000)
        points.setBalance(2L, 0)
        val initial = points.balances.toMap()
        val c = challenge(
            10L, Bet.Point(20_000),
            listOf(signed(1L, ParticipantRole.CHALLENGER, Outcome.LOSE), signed(2L, outcome = Outcome.WIN)),
            ChallengeStatus.COMPLETED,
        )

        val settled = service.settle(c, at)

        assertEquals(listOf(0L, 40_000L), settled.participants.map { it.payout })
        assertEquals(listOf(listOf(1L, 2L)), points.locks, "서명자 전원 잠금 — userId 오름차순")
        assertEquals(
            listOf(
                FakePointRepository.Call(2L, 10L, PointReason.BET_RELEASE, 20_000),
                FakePointRepository.Call(2L, 10L, PointReason.BET_TRANSFER, 20_000, counterpartyUserId = 1L),
                FakePointRepository.Call(1L, 10L, PointReason.BET_TRANSFER, -20_000, counterpartyUserId = 2L),
                FakePointRepository.Call(1L, 10L, PointReason.BET_RELEASE, 20_000),
            ),
            points.calls,
            "B ≥ 0 은 해제 먼저, B < 0 은 흐름 뒤에 해제",
        )
        assertEquals(-30_000L, points.balanceOf(1L), "판 종료로 판정 전보다 낮아지지 않는다(낸 사람 순변화 0)")
        assertEquals(40_000L, points.balanceOf(2L))
        assertEquals(emptyList<String>(), points.i1Violations(initial))
        assertSettlementInvariants(settled, initial)
    }

    @Test
    fun `settle L19 - 해제하면 0 이상이 되는 음수(−10,000, 판돈 20,000)도 TRANSFER 행이 0 을 가로지르지 않는다`() {
        // 해제를 먼저 쓰면 −10,000 → +10,000 → TRANSFER −20,000 → −10,000 으로 TRANSFER 행이 0 이상→음수가 된다(I1 위반).
        points.setBalance(1L, -10_000)
        points.setBalance(2L, 5_000)
        val initial = points.balances.toMap()
        val c = challenge(
            10L, Bet.Point(20_000),
            listOf(signed(1L, ParticipantRole.CHALLENGER, Outcome.LOSE), signed(2L, outcome = Outcome.WIN)),
            ChallengeStatus.COMPLETED,
        )

        service.settle(c, at)

        assertEquals(-10_000L, points.balanceOf(1L))
        assertEquals(45_000L, points.balanceOf(2L))
        assertEquals(emptyList<String>(), points.i1Violations(initial))
    }

    @Test
    fun `settle L19 - 음수 잔액인 받는 사람은 받는 흐름 뒤 해제로 회복한다 (그룹, 기권 섞임)`() {
        points.setBalance(1L, -20_000)
        points.setBalance(2L, 0)
        points.setBalance(3L, 7_000)
        val initial = points.balances.toMap()
        val c = challenge(
            10L, Bet.Point(15_000),
            listOf(
                signed(1L, ParticipantRole.CHALLENGER, Outcome.WIN),
                signed(2L, outcome = Outcome.LOSE).copy(forfeited = true),
                signed(3L, outcome = Outcome.LOSE),
            ),
            ChallengeStatus.COMPLETED,
        )

        val settled = service.settle(c, at)

        assertEquals(listOf(45_000L, 0L, 0L), settled.participants.map { it.payout })
        assertEquals(25_000L, points.balanceOf(1L), "−20,000 + 15,000(해제) + 30,000(받음)")
        assertEquals(0L, points.balanceOf(2L))
        assertEquals(7_000L, points.balanceOf(3L))
        assertEquals(emptyList<String>(), points.i1Violations(initial))
        assertSettlementInvariants(settled, initial)
    }

    @Test
    fun `refundSigned L19 - 음수 잔액인 서명자에게도 환불이 들어간다 (증가는 조건 없음)`() {
        points.setBalance(1L, -20_000)
        points.setBalance(2L, 0)
        val initial = points.balances.toMap()
        val c = challenge(10L, Bet.Point(5_000), listOf(signed(1L, ParticipantRole.CHALLENGER), signed(2L)), ChallengeStatus.REJECTED)

        service.refundSigned(listOf(c), at)

        assertEquals(-15_000L, points.balanceOf(1L))
        assertEquals(5_000L, points.balanceOf(2L))
        assertEquals(emptyList<String>(), points.i1Violations(initial))
    }

    @Test
    fun `lockStake L19 - 잔액이 음수면 어떤 금액도 걸 수 없다`() {
        points.setBalance(1L, -1)

        assertFalse(service.lockStake(7L, Bet.Point(1), 1L, at))
        assertEquals(mapOf(1L to false), service.canAfford(listOf(1L), 1))
        assertTrue(points.ledger.isEmpty())
    }

    @Test
    fun `change L19 - SETTLE·BET_TRANSFER 차감은 조건부 경로로 쓸 수 없다 (전용 메서드로만)`() {
        points.setBalance(1L, 100_000)
        assertThrows<IllegalArgumentException> { points.change(1L, null, PointReason.SETTLE, -1, at, counterpartyUserId = 2L) }
        assertThrows<IllegalArgumentException> { points.change(1L, 10L, PointReason.BET_TRANSFER, -1, at, counterpartyUserId = 2L) }
        assertTrue(points.ledger.isEmpty())
    }

    /**
     * 불변식 (spec 1·2·4, 이 판 기준):
     * 1. Σ BET_LOCK(가정: 서명자 × −betPoint) + Σ BET_RELEASE = 0, Σ BET_TRANSFER = 0
     * 2. 상대방 행 전체 합 0, 쌍마다 내 장부 = −상대 장부
     * 4. 잔액 변화 = Σ 원장 ([initial] 없으면 0 에서 시작)
     * + payout = 내 RELEASE + 내 TRANSFER
     */
    private fun assertSettlementInvariants(settled: Challenge, initial: Map<Long, Long> = emptyMap()) {
        val bet = (settled.bet as Bet.Point).amount
        val rows = points.findLedgerByChallenge(settled.id!!)
        assertEquals(0L, -bet * settled.signed.size + rows.filter { it.reason == PointReason.BET_RELEASE }.sumOf { it.amount }, "불변식 1 LOCK+RELEASE")
        val transfers = rows.filter { it.reason == PointReason.BET_TRANSFER }
        assertEquals(0L, transfers.sumOf { it.amount }, "불변식 1 Σ TRANSFER = 0")
        val pair = transfers.groupBy { it.userId to it.counterpartyUserId!! }.mapValues { (_, v) -> v.sumOf { it.amount } }
        pair.forEach { (k, v) -> assertEquals(-v, pair[k.second to k.first], "불변식 2 쌍 $k") }
        settled.signed.forEach { p ->
            assertEquals(rows.filter { it.userId == p.userId }.sumOf { it.amount }, p.payout, "payout = RELEASE + TRANSFER (${p.userId})")
            assertEquals((initial[p.userId] ?: 0L) + points.ledgerSumOf(p.userId), points.balanceOf(p.userId), "불변식 4 (${p.userId})")
        }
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
    fun `grantSignup - 100,000 SIGNUP_GRANT 1행, 두 번째는 유니크 위반`() {
        points.setBalance(1L, 0)

        service.grantSignup(1L, at)

        assertEquals(100_000L, PointPolicy.SIGNUP_GRANT_AMOUNT, "L2")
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
