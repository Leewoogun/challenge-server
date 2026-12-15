package com.lwg.challenge.domain.point

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/** [FriendLedger] — L9 확정 금액 · 방향 판정 · 목록 정렬(point-ledger 계약 §1·§4). */
class FriendLedgerTest {

    private val me = 1L
    private val friend = 2L
    private val at = LocalDateTime.of(2026, 12, 14, 15, 20)

    private fun sent(payer: Long, receiver: Long, amount: Long) =
        LedgerSettlement(id = 7, payerId = payer, receiverId = receiver, amount = amount, sentAt = at, confirmedAt = null)

    @Test
    fun `받을 쪽 - 보냈어요 없으면 전액 확정, 남는 돈 0`() {
        val l = FriendLedger.of(me, friend, 30_000, null, viewerPoints = 50_000)
        assertEquals(30_000L, l.confirmAmount)
        assertEquals(0L, l.remainingAfterConfirm)
        assertNull(l.sentAmount)
    }

    @Test
    fun `받을 쪽 - L9 보냈어요 금액 ≤ 받을 돈이면 그 금액, 나머지는 남는다`() {
        val l = FriendLedger.of(me, friend, 32_000, sent(friend, me, 25_000), viewerPoints = 50_000)
        assertEquals(25_000L, l.sentAmount)
        assertEquals(at, l.sentAt)
        assertEquals(25_000L, l.confirmAmount)
        assertEquals(7_000L, l.remainingAfterConfirm)
        assertTrue(l.needsAction, "받을 쪽 + 상대 보냈어요 = 할 일")
    }

    @Test
    fun `받을 쪽 - L9 보냈어요 금액이 받을 돈보다 크면(낡음) 현재 전액`() {
        val l = FriendLedger.of(me, friend, 3_000, sent(friend, me, 5_000), viewerPoints = 50_000)
        assertEquals(5_000L, l.sentAmount, "기록은 그대로 보인다")
        assertEquals(3_000L, l.confirmAmount)
        assertEquals(0L, l.remainingAfterConfirm)
    }

    @Test
    fun `방향이 뒤집힌 낡은 보냈어요는 없는 것으로 본다`() {
        // 내가 줄 쪽일 때 보냈어요 → 판 결과로 내가 받을 쪽이 됨.
        val flipped = FriendLedger.of(me, friend, 4_000, sent(me, friend, 9_000), viewerPoints = 50_000)
        assertNull(flipped.sentAmount)
        assertEquals(4_000L, flipped.confirmAmount)
        assertFalse(flipped.needsAction, "상대가 보냈다는 기록이 아니다")
        // 장부 0 이면 어느 쪽도 줄 돈이 없다.
        assertNull(FriendLedger.validOpen(me, friend, 0, sent(me, friend, 9_000)))
    }

    @Test
    fun `줄 쪽 - confirmAmount 없음, 보냈어요 전이면 할 일, 보낸 뒤엔 대기`() {
        val before = FriendLedger.of(me, friend, -5_000, null, viewerPoints = 50_000)
        assertNull(before.confirmAmount)
        assertNull(before.remainingAfterConfirm)
        assertTrue(before.needsAction)
        val after = FriendLedger.of(me, friend, -5_000, sent(me, friend, 5_000), viewerPoints = 50_000)
        assertEquals(5_000L, after.sentAmount)
        assertFalse(after.needsAction)
    }

    @Test
    fun `목록 정렬 - 할 일 먼저, 그다음 금액 큰 순, 그다음 id 오름차순`() {
        val bigNoAction = FriendLedger.of(me, 10, 50_000, null, viewerPoints = 50_000)           // 받을 쪽, 상대 안 보냄 → 할 일 없음
        val smallAction = FriendLedger.of(me, 11, 1_000, sent(11, me, 1_000), viewerPoints = 50_000) // 받을 쪽, 상대 보냄 → 할 일
        val payAction = FriendLedger.of(me, 12, -2_000, null, viewerPoints = 50_000)              // 줄 쪽, 아직 안 보냄 → 할 일
        val paySent = FriendLedger.of(me, 13, -50_000, sent(me, 13, 50_000), viewerPoints = 50_000) // 줄 쪽, 보냄 → 할 일 없음
        val tieA = FriendLedger.of(me, 14, 7_000, null, viewerPoints = 50_000)
        val tieB = FriendLedger.of(me, 9, -7_000, sent(me, 9, 7_000), viewerPoints = 50_000)

        val sorted = listOf(bigNoAction, smallAction, payAction, paySent, tieA, tieB).sortedWith(FriendLedger.LIST_ORDER)

        assertEquals(listOf(12L, 11L, 10L, 13L, 9L, 14L), sorted.map { it.friendId })
    }

    // ─── pointsAfterConfirm (L19 — design 확인 다이얼로그) ───────────

    @Test
    fun `pointsAfterConfirm - 확정 뒤 내 잔액 = 지금 잔액 − confirmAmount, 음수여도 그대로 (L19 spec 예시 −20,000)`() {
        // 받을 30,000 · 줄 100,000 · 묶임 20,000 → 잔액 10,000 → 확정하면 −20,000.
        val l = FriendLedger.of(me, friend, 30_000, null, viewerPoints = 10_000)
        assertEquals(30_000L, l.confirmAmount)
        assertEquals(-20_000L, l.pointsAfterConfirm)
        // L9 — 보냈어요 금액으로 확정되면 그 금액만 빠진다.
        assertEquals(-15_000L, FriendLedger.of(me, friend, 32_000, sent(friend, me, 25_000), viewerPoints = 10_000).pointsAfterConfirm)
        // 이미 음수인 잔액에서도 계산한다.
        assertEquals(-8_000L, FriendLedger.of(me, friend, 3_000, null, viewerPoints = -5_000).pointsAfterConfirm)
        assertEquals(97_000L, FriendLedger.of(me, friend, 3_000, null, viewerPoints = 100_000).pointsAfterConfirm)
    }

    @Test
    fun `pointsAfterConfirm - confirmAmount 가 null(줄 쪽·0)이면 null`() {
        assertNull(FriendLedger.of(me, friend, -5_000, null, viewerPoints = 10_000).pointsAfterConfirm)
        assertNull(FriendLedger.of(me, friend, 0, null, viewerPoints = 10_000).pointsAfterConfirm)
    }
}
