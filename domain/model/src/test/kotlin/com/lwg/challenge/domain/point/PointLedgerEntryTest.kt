package com.lwg.challenge.domain.point

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.time.LocalDateTime

/** [PointLedgerEntry] 불변식 — V19 DB CHECK(부호·challenge_id·counterparty)와 같은 규칙인지. */
class PointLedgerEntryTest {

    private val at = LocalDateTime.of(2026, 12, 14, 0, 0)

    private fun entry(reason: PointReason, amount: Long, challengeId: Long?, counterparty: Long? = null) =
        PointLedgerEntry(id = null, userId = 1L, challengeId = challengeId, reason = reason, amount = amount, createdAt = at, counterpartyUserId = counterparty)

    @Test
    fun `장부 사유는 ± 허용 0 금지, 상대방 필수`() {
        listOf(PointReason.BET_TRANSFER to 10L, PointReason.SETTLE to null, PointReason.FORFEIT to null).forEach { (r, cid) ->
            assertDoesNotThrow { entry(r, 5, cid, 2L) }
            assertDoesNotThrow { entry(r, -5, cid, 2L) }
            assertThrows<IllegalArgumentException>("$r 0") { entry(r, 0, cid, 2L) }
            assertThrows<IllegalArgumentException>("$r 상대방 없음") { entry(r, 5, cid, null) }
            assertThrows<IllegalArgumentException>("$r 자기 자신") { entry(r, 5, cid, 1L) }
        }
    }

    @Test
    fun `챌린지 사유는 challengeId 필수, SETTLE FORFEIT 지급은 없다`() {
        assertThrows<IllegalArgumentException> { entry(PointReason.BET_TRANSFER, 5, null, 2L) }
        assertThrows<IllegalArgumentException> { entry(PointReason.SETTLE, 5, 10L, 2L) }
        assertThrows<IllegalArgumentException> { entry(PointReason.BET_RELEASE, 5, null) }
        assertThrows<IllegalArgumentException> { entry(PointReason.SIGNUP_GRANT, 5, 10L) }
    }

    @Test
    fun `해제 환불 지급 레거시 지급은 양수만, LOCK 은 음수만, 상대방 없음`() {
        listOf(PointReason.BET_RELEASE, PointReason.BET_REFUND, PointReason.BET_PAYOUT).forEach { r ->
            assertDoesNotThrow { entry(r, 1, 10L) }
            assertThrows<IllegalArgumentException> { entry(r, -1, 10L) }
            assertThrows<IllegalArgumentException> { entry(r, 1, 10L, 2L) }
        }
        assertDoesNotThrow { entry(PointReason.BET_LOCK, -1, 10L) }
        assertThrows<IllegalArgumentException> { entry(PointReason.BET_LOCK, 1, 10L) }
        assertDoesNotThrow { entry(PointReason.SIGNUP_GRANT, PointPolicy.SIGNUP_GRANT_AMOUNT, null) }
    }

    @Test
    fun `가입 지급은 100,000 (L2)`() {
        assertEquals(100_000L, PointPolicy.SIGNUP_GRANT_AMOUNT)
    }
}
