package com.lwg.challenge.service.point

import com.lwg.challenge.domain.point.PointLedgerEntry
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.point.PointRepository
import java.time.LocalDateTime

/**
 * [PointRepository] 메모리 fake (point-bet).
 *
 * 실구현의 성질을 흉내 낸다:
 * - 잔액 경계 세 갈래(L19, 포트 KDoc) — [change]: 차감은 결과 ≥ 0 일 때만·증가는 항상, SETTLE·BET_TRANSFER 차감은
 *   `IllegalArgumentException` / [debitTransferPayer]: 이미 음수이거나 빼도 0 이상 / [debitSettleReceiver]: 무조건.
 *   조건 불만족·사용자 없음이면 **아무것도 쓰지 않고** false.
 * - V19 부분 유니크 — 위반 시 예외(실구현은 인프라 예외로 롤백):
 *   상대방 없는 챌린지 사유 `(challenge_id, user_id, reason)` · BET_TRANSFER `(challenge_id, user_id, counterparty)` ·
 *   지급 `(user_id)` · FORFEIT `(user_id, counterparty)`. SETTLE 은 유니크 없음.
 *
 * ⚠️ 트랜잭션 롤백은 흉내 내지 못한다 — 예외 뒤 이미 쓴 행은 남는다. 롤백 단언은 통합 테스트 몫이다.
 *
 * 사용자 행 존재는 [balances] 키로 판단한다. 기본값으로 [defaultUsers] 를 잔액과 함께 미리 둔다.
 */
class FakePointRepository(
    initialBalances: Map<Long, Long> = emptyMap(),
) : PointRepository {

    val balances: MutableMap<Long, Long> = initialBalances.toMutableMap()
    val ledger: MutableList<PointLedgerEntry> = mutableListOf()

    /** change() 호출 순서 기록 (성공·실패 모두) — 잠금 순서(userId 오름차순) 단언용. */
    val calls: MutableList<Call> = mutableListOf()

    data class Call(
        val userId: Long,
        val challengeId: Long?,
        val reason: PointReason,
        val amount: Long,
        val counterpartyUserId: Long? = null,
    )

    private var nextId = 1L

    fun setBalance(userId: Long, amount: Long) {
        balances[userId] = amount
    }

    override fun change(
        userId: Long,
        challengeId: Long?,
        reason: PointReason,
        amount: Long,
        at: LocalDateTime,
        counterpartyUserId: Long?,
    ): Boolean {
        require(amount > 0 || !reason.hasDedicatedDebit) { "$reason 차감은 전용 메서드로(L19): userId=$userId, amount=$amount" }
        calls += Call(userId, challengeId, reason, amount, counterpartyUserId)
        val current = balances[userId] ?: return false
        if (amount < 0 && current + amount < 0) return false
        return write(userId, challengeId, reason, amount, at, counterpartyUserId)
    }

    override fun debitTransferPayer(userId: Long, challengeId: Long, receiverId: Long, amount: Long, at: LocalDateTime): Boolean {
        require(amount > 0)
        calls += Call(userId, challengeId, PointReason.BET_TRANSFER, -amount, receiverId)
        val current = balances[userId] ?: return false
        if (current >= 0 && current - amount < 0) return false
        return write(userId, challengeId, PointReason.BET_TRANSFER, -amount, at, receiverId)
    }

    /** [debitSettleReceiver] 호출 기록 — "무조건 경로는 SETTLE 받는 쪽뿐" 단언용. */
    val unconditionalDebits: MutableList<Call> = mutableListOf()

    override fun debitSettleReceiver(userId: Long, payerId: Long, amount: Long, at: LocalDateTime): Boolean {
        require(amount > 0)
        val call = Call(userId, null, PointReason.SETTLE, -amount, payerId)
        calls += call
        unconditionalDebits += call
        if (balances[userId] == null) return false
        return write(userId, null, PointReason.SETTLE, -amount, at, payerId)
    }

    private fun write(userId: Long, challengeId: Long?, reason: PointReason, amount: Long, at: LocalDateTime, counterpartyUserId: Long?): Boolean {
        val current = balances.getValue(userId)

        val duplicate = ledger.any {
            it.userId == userId && when {
                reason.isGrant -> it.reason.isGrant
                reason == PointReason.SETTLE -> false
                reason == PointReason.FORFEIT -> it.reason == reason && it.counterpartyUserId == counterpartyUserId
                reason == PointReason.BET_TRANSFER ->
                    it.reason == reason && it.challengeId == challengeId && it.counterpartyUserId == counterpartyUserId
                else -> it.reason == reason && it.challengeId == challengeId
            }
        }
        check(!duplicate) { "UNIQUE 위반 흉내: userId=$userId, challengeId=$challengeId, reason=$reason, counterparty=$counterpartyUserId" }

        val entry = PointLedgerEntry(
            id = nextId++,
            userId = userId,
            challengeId = challengeId,
            reason = reason,
            amount = amount,
            createdAt = at,
            counterpartyUserId = counterpartyUserId,
        )
        balances[userId] = current + amount
        ledger += entry
        return true
    }

    override fun balanceOf(userId: Long): Long? = balances[userId]

    /** [balancesOf] 호출 기록 — "TEXT 는 잔액을 보지 않는다" 단언용. */
    val balanceReads: MutableList<Collection<Long>> = mutableListOf()

    override fun balancesOf(userIds: Collection<Long>): Map<Long, Long> {
        balanceReads += userIds.toList()
        return userIds.mapNotNull { id -> balances[id]?.let { id to it } }.toMap()
    }

    override fun findLedgerByUser(userId: Long): List<PointLedgerEntry> = ledger.filter { it.userId == userId }

    override fun findLedgerByChallenge(challengeId: Long): List<PointLedgerEntry> =
        ledger.filter { it.challengeId == challengeId }

    // ─── point-ledger ─────────────────────────────────────────────

    /** lockUsers 호출 기록 — 잠금 대상·순서 단언용. */
    val locks: MutableList<List<Long>> = mutableListOf()

    override fun lockUsers(userIds: Collection<Long>) {
        locks += userIds.toSortedSet().toList()
    }

    override fun friendBalancesOf(userId: Long): Map<Long, Long> =
        ledger.filter { it.userId == userId && it.counterpartyUserId != null }
            .groupBy { it.counterpartyUserId!! }
            .mapValues { (_, rows) -> rows.sumOf { it.amount } }

    override fun friendBalance(userId: Long, friendId: Long): Long =
        ledger.filter { it.userId == userId && it.counterpartyUserId == friendId }.sumOf { it.amount }

    override fun findFriendLedgerPage(userId: Long, friendId: Long, nextLedgerEntryId: Long?, limit: Int): List<PointLedgerEntry> =
        ledger.filter { it.userId == userId && it.counterpartyUserId == friendId && (nextLedgerEntryId == null || it.id!! <= nextLedgerEntryId) }
            .sortedByDescending { it.id }
            .take(limit)

    override fun netTransfersOf(userId: Long, challengeIds: Collection<Long>): Map<Long, Long> =
        ledger.filter { it.userId == userId && it.reason == PointReason.BET_TRANSFER && it.challengeId in challengeIds }
            .groupBy { it.challengeId!! }
            .mapValues { (_, rows) -> rows.sumOf { it.amount } }

    override fun findLockedChallengeIds(userId: Long): List<Long> {
        val mine = ledger.filter { it.userId == userId && it.challengeId != null }.groupBy { it.challengeId!! }
        return mine.filter { (_, rows) ->
            rows.any { it.reason == PointReason.BET_LOCK } &&
                rows.none { it.reason in setOf(PointReason.BET_REFUND, PointReason.BET_RELEASE, PointReason.BET_PAYOUT) }
        }.keys.sortedDescending()
    }

    /**
     * I1(L19 재정의) — 사용자별로 [initial] 잔액에서 원장 id 순 누적합을 따라가며:
     * ① 모든 `BET_LOCK` 직후 잔액 ≥ 0 ② 0 이상에서 음수로 내려가는 행은 `SETTLE`(받는 쪽, 음수 금액)뿐.
     * 위반 행 설명 목록을 돌려준다(빈 목록 = 통과).
     */
    fun i1Violations(initial: Map<Long, Long>): List<String> =
        ledger.sortedBy { it.id }.groupBy { it.userId }.flatMap { (userId, rows) ->
            var running = initial[userId] ?: 0L
            rows.mapNotNull { r ->
                val prev = running
                running += r.amount
                when {
                    r.reason == PointReason.BET_LOCK && running < 0 -> "BET_LOCK 뒤 음수: $r ($prev→$running)"
                    prev >= 0 && running < 0 && r.reason != PointReason.SETTLE -> "${r.reason} 가 0 이상→음수: $r ($prev→$running)"
                    else -> null
                }
            }
        }

    /** 불변식: 원장이 있는 사용자마다 `잔액 - 초기 잔액 == Σ원장`. 초기 잔액을 넘겨 확인한다. */
    fun ledgerSumOf(userId: Long): Long = ledger.filter { it.userId == userId }.sumOf { it.amount }
}
