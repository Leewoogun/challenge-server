package com.lwg.challenge.domain.point

import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.challenge.ChallengeVerdict.Standing
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.point.PointSettlement.Stake
import com.lwg.challenge.domain.point.PointSettlement.Transfer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [PointSettlement] — point-ledger L4 경우표·L5 나머지·spec 5명 예시·불변식(소멸 없음, 흐름 합 0) 전수.
 *
 * 🔴 경우표 케이스는 outcome 을 하드코딩하지 않고 [ChallengeVerdict.decideAll] 결과를 그대로 넣는다 —
 * 판정 → 정산 파이프라인을 고정하고, 정산이 판정 규칙 사본을 갖지 않음을 보인다.
 */
class PointSettlementTest {

    private fun verified() = Standing(verified = true, forfeited = false)
    private fun unverified() = Standing(verified = false, forfeited = false)
    private fun forfeited() = Standing(verified = false, forfeited = true)

    /** 판정 → 정산. 입력은 decideAll 결과 outcome + 기권 여부뿐. */
    private fun settle(standings: List<Standing>, betPoint: Long): PointSettlement.Result {
        val outcomes = ChallengeVerdict.decideAll(standings)
        val stakes = standings.zip(outcomes) { s, o -> Stake(outcome = o, forfeited = s.forfeited) }
        return PointSettlement.distribute(stakes, betPoint).also { assertInvariants(stakes, betPoint, it) }
    }

    /**
     * 불변식:
     * - Σpayout = pot (소멸 없음), payout ≥ 0, 받지 않는 사람 payout 0
     * - 흐름 금액 ≥ 1, 낸 사람마다 낸 합 = betPoint, 받는 사람은 내지 않고 낸 사람은 받지 않는다
     * - 받는 사람 payout = betPoint + 받은 흐름 합 (spec 원장 관점: 각자 RELEASE + TRANSFER 합)
     * - 쌍(낸 사람, 받는 사람)마다 흐름 최대 1건 — 계약 §2 "한 판 = 한 줄"
     */
    private fun assertInvariants(stakes: List<Stake>, betPoint: Long, r: PointSettlement.Result) {
        assertEquals(r.pot, r.payouts.sum(), "Σpayout == pot: $r")
        assertTrue(r.payouts.all { it >= 0 }, "payout 음수 없음: $r")
        val receivers = r.receiverIndices.toSet()
        assertTrue(receivers.isNotEmpty(), "받는 사람은 항상 있다: $r")
        stakes.indices.filterNot { it in receivers }.forEach { p ->
            assertEquals(0L, r.payouts[p], "받지 않는 사람 payout 0: $r")
            assertEquals(betPoint, r.transfers.filter { it.payerIndex == p }.sumOf { it.amount }, "낸 사람 합 = betPoint: $r")
        }
        receivers.forEach { i ->
            assertEquals(betPoint + r.transfers.filter { it.receiverIndex == i }.sumOf { it.amount }, r.payouts[i], "받는 사람 payout: $r")
        }
        assertTrue(r.transfers.all { it.amount >= 1 && it.payerIndex !in receivers && it.receiverIndex in receivers }, "흐름 방향·금액: $r")
        // 원장 Σ BET_TRANSFER = 0 은 흐름 1건 = 두 줄(+x/−x)이라 구조로 성립한다 — PointServiceTest·E2E 가 원장에서 본다.
        assertEquals(r.transfers.size, r.transfers.map { it.payerIndex to it.receiverIndex }.toSet().size, "쌍당 1건: $r")
    }

    // ---------- L4 경우표 ----------

    @Test
    fun `L4-1 승패 갈림 - 진 사람 몫을 이긴 사람들이 나눈다`() {
        val r = settle(listOf(verified(), verified(), unverified()), 1000)
        assertEquals(3000, r.pot)
        assertEquals(listOf(0, 1), r.receiverIndices)
        assertEquals(listOf(Transfer(2, 0, 500), Transfer(2, 1, 500)), r.transfers)
        assertEquals(listOf(1500L, 1500L, 0L), r.payouts)
    }

    @Test
    fun `L4-2 전원 무승부 - 흐름 없이 각자 자기 몫`() {
        val r = settle(listOf(verified(), verified(), verified()), 1000)
        assertTrue(r.transfers.isEmpty())
        assertEquals(listOf(1000L, 1000L, 1000L), r.payouts)
    }

    @Test
    fun `L4-3 전원 실패 - 소멸 없이 기권하지 않은 전원이 받는다 = 흐름 없이 각자 자기 몫`() {
        val standings = listOf(unverified(), unverified(), unverified())
        assertEquals(List(3) { Outcome.BOTH_LOSE }, ChallengeVerdict.decideAll(standings))
        val r = settle(standings, 1000)
        assertEquals(listOf(0, 1, 2), r.receiverIndices)
        assertTrue(r.transfers.isEmpty())
        assertEquals(listOf(1000L, 1000L, 1000L), r.payouts)
    }

    @Test
    fun `L4-4 기권 + 무승부 - 남은 사람이 기권자 몫을 나눈다`() {
        val standings = listOf(verified(), verified(), forfeited())
        assertEquals(listOf(Outcome.DRAW, Outcome.DRAW, Outcome.LOSE), ChallengeVerdict.decideAll(standings))
        val r = settle(standings, 1000)
        assertEquals(listOf(Transfer(2, 0, 500), Transfer(2, 1, 500)), r.transfers)
        assertEquals(listOf(1500L, 1500L, 0L), r.payouts)
    }

    @Test
    fun `L4-5 기권 + 남은 사람 전원 실패 - WIN DRAW 가 없으니 기권하지 않은 사람 전원이 기권자 몫을 나눈다`() {
        val standings = listOf(unverified(), forfeited(), unverified())
        assertEquals(listOf(Outcome.BOTH_LOSE, Outcome.LOSE, Outcome.BOTH_LOSE), ChallengeVerdict.decideAll(standings))
        val r = settle(standings, 1000)
        assertEquals(listOf(0, 2), r.receiverIndices)
        assertEquals(listOf(Transfer(1, 0, 500), Transfer(1, 2, 500)), r.transfers)
        assertEquals(listOf(1500L, 0L, 1500L), r.payouts)
    }

    @Test
    fun `L4-6 1대1 기권 - 남은 사람이 기권자 몫 전부`() {
        val r = settle(listOf(unverified(), forfeited()), 1000)
        assertEquals(listOf(Transfer(1, 0, 1000)), r.transfers)
        assertEquals(listOf(2000L, 0L), r.payouts)
    }

    @Test
    fun `L4 1대1 승패 - 진 사람 몫 전부가 이긴 사람에게`() {
        val r = settle(listOf(unverified(), verified()), 7000)
        assertEquals(listOf(Transfer(0, 1, 7000)), r.transfers)
        assertEquals(listOf(0L, 14000L), r.payouts)
    }

    @Test
    fun `L4 기권자는 어떤 경우에도 받지 않는다 - 그룹 기권 + 승패 갈림`() {
        val standings = listOf(verified(), forfeited(), unverified(), verified())
        val r = settle(standings, 1001)
        assertEquals(listOf(0, 3), r.receiverIndices)
        assertEquals(0L, r.payouts[1])
        assertEquals(0L, r.payouts[2])
    }

    // ---------- 🟡 전원 기권 (실제 판에서는 도달하지 않음 — decideAll KDoc 0행) ----------

    @Test
    fun `전원 기권 - 받는 사람 = 전원, 흐름 없이 각자 자기 몫 (소멸 없음 유지)`() {
        val standings = listOf(forfeited(), forfeited(), forfeited())
        assertEquals(List(3) { Outcome.BOTH_LOSE }, ChallengeVerdict.decideAll(standings))
        val r = settle(standings, 1000)
        assertEquals(listOf(0, 1, 2), r.receiverIndices)
        assertTrue(r.transfers.isEmpty())
        assertEquals(listOf(1000L, 1000L, 1000L), r.payouts)
    }

    // ---------- L5 나머지 ----------

    @Test
    fun `L5 spec 예시 - 5명 1000씩 A B C 승리 D E 패배`() {
        // A(신청자) · B · C 인증, D · E 미인증.
        val r = settle(listOf(verified(), verified(), verified(), unverified(), unverified()), 1000)
        assertEquals(5000, r.pot)
        assertEquals(
            listOf(
                Transfer(3, 0, 334), Transfer(3, 1, 333), Transfer(3, 2, 333), // D → A / B / C
                Transfer(4, 0, 334), Transfer(4, 1, 333), Transfer(4, 2, 333), // E → A / B / C
            ),
            r.transfers,
        )
        // 장부 변화(= payout − 자기 몫): A +668 · B +666 · C +666 · D −1,000 · E −1,000 (합계 0).
        val net = r.payouts.map { it - 1000 }
        assertEquals(listOf(668L, 666L, 666L, -1000L, -1000L), net)
        assertEquals(0L, net.sum())
    }

    @Test
    fun `L5 나머지는 받는 사람 중 문서 순서 첫 사람 - 신청자가 받는 사람이 아니면 다음 사람`() {
        val r = settle(listOf(unverified(), verified(), verified()), 1001)
        assertEquals(listOf(Transfer(0, 1, 501), Transfer(0, 2, 500)), r.transfers)
        assertEquals(listOf(0L, 1502L, 1501L), r.payouts)
    }

    @Test
    fun `L5 betPoint 가 받는 사람 수보다 작으면 0 인 흐름은 만들지 않는다 - 나머지가 첫 사람에게`() {
        val r = settle(listOf(verified(), verified(), verified(), unverified()), 2)
        // floor(2 ÷ 3) = 0, 나머지 2 → 첫 받는 사람.
        assertEquals(listOf(Transfer(3, 0, 2)), r.transfers)
        assertEquals(listOf(4L, 2L, 2L, 0L), r.payouts)
    }

    @Test
    fun `L5 낸 사람이 여럿이면 각자 따로 나눈다 - 나머지는 낸 사람마다 첫 받는 사람`() {
        val r = settle(listOf(verified(), unverified(), verified(), unverified(), unverified()), 1001)
        assertEquals(
            listOf(
                Transfer(1, 0, 501), Transfer(1, 2, 500),
                Transfer(3, 0, 501), Transfer(3, 2, 500),
                Transfer(4, 0, 501), Transfer(4, 2, 500),
            ),
            r.transfers,
        )
        assertEquals(listOf(1001L + 1503L, 0L, 1001L + 1500L, 0L, 0L), r.payouts)
    }

    // ---------- 불변식 전수 ----------

    @Test
    fun `불변식 - N=2~5 전 판정 입력(인증·기권) 조합 x betPoint 가 decideAll 을 거쳐 전부 성립`() {
        val kinds = listOf(verified(), unverified(), forfeited())
        var cases = 0
        for (n in 2..5) {
            val combos = (1..n).fold(listOf(emptyList<Standing>())) { acc, _ -> acc.flatMap { p -> kinds.map { p + it } } }
            for (standings in combos) {
                for (bp in listOf(1L, 2L, 7L, 999L, 1000L, 1001L, 100_000L)) {
                    val r = settle(standings, bp)
                    assertEquals(bp * n, r.pot)
                    // 기권자는 (전원 기권이 아니면) 받지 않는다 — P10 유지.
                    if (standings.any { !it.forfeited }) {
                        standings.indices.filter { standings[it].forfeited }.forEach { assertEquals(0L, r.payouts[it]) }
                    }
                    cases++
                }
            }
        }
        assertEquals((9 + 27 + 81 + 243) * 7, cases)
    }

    @Test
    fun `불변식 - N=2~5 전 outcome x 기권 조합(판정 밖 입력 포함)에서도 소멸 없고 흐름 합 0`() {
        val kinds = Outcome.entries.flatMap { o -> listOf(Stake(o, false), Stake(o, true)) }
        var cases = 0
        for (n in 2..4) {
            val combos = (1..n).fold(listOf(emptyList<Stake>())) { acc, _ -> acc.flatMap { p -> kinds.map { p + it } } }
            for (stakes in combos) {
                for (bp in listOf(1L, 3L, 1000L)) {
                    assertInvariants(stakes, bp, PointSettlement.distribute(stakes, bp))
                    cases++
                }
            }
        }
        assertEquals((64 + 512 + 4096) * 3, cases)
    }

    // ---------- 경계 ----------

    @Test
    fun `경계 - betPoint 0 과 2명 미만은 거부`() {
        val two = listOf(Stake(Outcome.WIN, false), Stake(Outcome.LOSE, false))
        assertThrows<IllegalArgumentException> { PointSettlement.distribute(two, 0) }
        assertThrows<IllegalArgumentException> { PointSettlement.distribute(emptyList(), 1000) }
        assertThrows<IllegalArgumentException> { PointSettlement.distribute(two.take(1), 1000) }
    }

    @Test
    fun `경계 - 판돈 오버플로는 ArithmeticException`() {
        assertThrows<ArithmeticException> {
            PointSettlement.distribute(listOf(Stake(Outcome.WIN, false), Stake(Outcome.LOSE, false)), Long.MAX_VALUE)
        }
    }
}
