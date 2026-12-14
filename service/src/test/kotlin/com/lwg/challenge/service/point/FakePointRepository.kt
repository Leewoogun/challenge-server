package com.lwg.challenge.service.point

import com.lwg.challenge.domain.point.PointLedgerEntry
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.point.PointRepository
import java.time.LocalDateTime

/**
 * [PointRepository] 메모리 fake (point-bet).
 *
 * 실구현의 세 성질을 흉내 낸다:
 * - 조건부 UPDATE — `balance + amount < 0` 이거나 사용자가 없으면 **아무것도 쓰지 않고** false.
 * - `UNIQUE(challenge_id, user_id, reason)` — 위반 시 예외(실구현은 인프라 예외로 롤백).
 * - 지급 부분 유니크 `(user_id, reason) WHERE challenge_id IS NULL`.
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

    data class Call(val userId: Long, val challengeId: Long?, val reason: PointReason, val amount: Long)

    private var nextId = 1L

    fun setBalance(userId: Long, amount: Long) {
        balances[userId] = amount
    }

    override fun change(userId: Long, challengeId: Long?, reason: PointReason, amount: Long, at: LocalDateTime): Boolean {
        calls += Call(userId, challengeId, reason, amount)
        val current = balances[userId] ?: return false
        if (current + amount < 0) return false

        val duplicate = ledger.any {
            it.userId == userId && it.reason == reason &&
                (it.challengeId == challengeId) && (challengeId != null || reason.isGrant)
        }
        check(!duplicate) { "UNIQUE 위반 흉내: userId=$userId, challengeId=$challengeId, reason=$reason" }

        val entry = PointLedgerEntry(
            id = nextId++,
            userId = userId,
            challengeId = challengeId,
            reason = reason,
            amount = amount,
            createdAt = at,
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

    /** 불변식: 원장이 있는 사용자마다 `잔액 - 초기 잔액 == Σ원장`. 초기 잔액을 넘겨 확인한다. */
    fun ledgerSumOf(userId: Long): Long = ledger.filter { it.userId == userId }.sumOf { it.amount }
}
