package com.lwg.challenge.domain.point

import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.challenge.ChallengeVerdict.Standing
import com.lwg.challenge.domain.challenge.Outcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * [PointSettlement] — spec P8 경우표·P9 나머지·불변식 `Σpayout + burned = pot`.
 *
 * 🔴 경우표 케이스는 outcome 을 하드코딩하지 않고 [ChallengeVerdict.decideAll] 결과를 그대로 넣는다 —
 * 판정 → 정산 파이프라인을 고정하고, 정산이 판정 규칙 사본을 갖지 않음을 보인다.
 */
class PointSettlementTest {

    private fun verified() = Standing(verified = true, forfeited = false)
    private fun unverified() = Standing(verified = false, forfeited = false)
    private fun forfeited() = Standing(verified = false, forfeited = true)

    private fun settle(standings: List<Standing>, betPoint: Long): PointSettlement.Result =
        PointSettlement.distribute(ChallengeVerdict.decideAll(standings), betPoint).also(::assertInvariant)

    private fun assertInvariant(r: PointSettlement.Result) {
        assertEquals(r.pot, r.payouts.sum() + r.burned, "Σpayout + burned == pot: $r")
        assertTrue(r.payouts.all { it >= 0 } && r.burned >= 0, "음수 없음: $r")
    }

    // ---------- P8 경우표 6행 ----------

    @Test
    fun `P8-1 승패 갈림 - 승자끼리 판돈을 나눈다`() {
        val r = settle(listOf(verified(), verified(), unverified()), 1000)
        assertEquals(3000, r.pot)
        assertEquals(listOf(1500L, 1500L, 0L), r.payouts)
        assertEquals(0, r.burned)
    }

    @Test
    fun `P8-2 전원 DRAW - 각자 건 만큼 돌려받는다`() {
        val r = settle(listOf(verified(), verified(), verified()), 1000)
        assertEquals(listOf(1000L, 1000L, 1000L), r.payouts)
        assertEquals(0, r.burned)
    }

    @Test
    fun `P8-3 전원 BOTH_LOSE - 전부 소멸`() {
        val r = settle(listOf(unverified(), unverified(), unverified()), 1000)
        assertEquals(listOf(0L, 0L, 0L), r.payouts)
        assertEquals(3000, r.burned)
    }

    @Test
    fun `P8-4 남은 사람 DRAW + 기권자 LOSE - 남은 사람이 기권자 몫까지 나눈다`() {
        val standings = listOf(verified(), verified(), forfeited())
        assertEquals(listOf(Outcome.DRAW, Outcome.DRAW, Outcome.LOSE), ChallengeVerdict.decideAll(standings))
        val r = settle(standings, 1000)
        assertEquals(listOf(1500L, 1500L, 0L), r.payouts)
        assertEquals(0, r.burned)
    }

    @Test
    fun `P8-5 남은 사람 BOTH_LOSE + 기권자 LOSE - 전부 소멸`() {
        val standings = listOf(unverified(), unverified(), forfeited())
        assertEquals(listOf(Outcome.BOTH_LOSE, Outcome.BOTH_LOSE, Outcome.LOSE), ChallengeVerdict.decideAll(standings))
        val r = settle(standings, 1000)
        assertEquals(listOf(0L, 0L, 0L), r.payouts)
        assertEquals(3000, r.burned)
    }

    @Test
    fun `P8-6 1대1 기권 - 남은 사람이 판돈 전부`() {
        val r = settle(listOf(unverified(), forfeited()), 1000)
        assertEquals(listOf(2000L, 0L), r.payouts)
        assertEquals(0, r.burned)
    }

    // ---------- P9 나머지 ----------

    @Test
    fun `P9 5명 1000씩 3승 - 첫 수령자 1668, 나머지 1666`() {
        val r = settle(listOf(verified(), verified(), verified(), unverified(), unverified()), 1000)
        assertEquals(5000, r.pot)
        assertEquals(listOf(1668L, 1666L, 1666L, 0L, 0L), r.payouts)
        assertEquals(0, r.burned)
    }

    @Test
    fun `P9 첫 수령자가 신청자가 아니면 문서 순서 첫 수령자가 나머지를 받는다`() {
        val r = settle(listOf(unverified(), verified(), verified()), 1001)
        assertEquals(3003, r.pot)
        assertEquals(listOf(0L, 1502L, 1501L), r.payouts)
    }

    // ---------- 불변식 전수 ----------

    @Test
    fun `불변식 - N=2~5 전 outcome 조합 x betPoint`() {
        var cases = 0
        for (n in 2..5) {
            val combos = (1..n).fold(listOf(emptyList<Outcome>())) { acc, _ ->
                acc.flatMap { p -> Outcome.entries.map { p + it } }
            }
            for (outcomes in combos) {
                for (bp in listOf(1L, 7L, 999L, 1000L, 1_000_000L)) {
                    val r = PointSettlement.distribute(outcomes, bp)
                    assertInvariant(r)
                    assertEquals(bp * n, r.pot)
                    val receivers = outcomes.indices.filter { outcomes[it] == Outcome.WIN || outcomes[it] == Outcome.DRAW }
                    outcomes.indices.filterNot { it in receivers }.forEach { assertEquals(0L, r.payouts[it]) }
                    if (receivers.isEmpty()) {
                        assertEquals(r.pot, r.burned)
                    } else {
                        assertEquals(0L, r.burned)
                        val share = r.pot / receivers.size
                        assertEquals(share + r.pot % receivers.size, r.payouts[receivers.first()])
                        receivers.drop(1).forEach { assertEquals(share, r.payouts[it]) }
                    }
                    cases++
                }
            }
        }
        assertEquals((16 + 64 + 256 + 1024) * 5, cases)
    }

    // ---------- 경계 ----------

    @Test
    fun `경계 - betPoint 0 과 빈 목록은 거부`() {
        assertThrows<IllegalArgumentException> { PointSettlement.distribute(listOf(Outcome.WIN, Outcome.LOSE), 0) }
        assertThrows<IllegalArgumentException> { PointSettlement.distribute(emptyList(), 1000) }
    }

    @Test
    fun `경계 - 판돈 오버플로는 ArithmeticException`() {
        assertThrows<ArithmeticException> {
            PointSettlement.distribute(listOf(Outcome.WIN, Outcome.LOSE), Long.MAX_VALUE)
        }
    }
}
