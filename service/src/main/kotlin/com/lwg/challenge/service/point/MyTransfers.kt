package com.lwg.challenge.service.point

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.point.PointRepository

/**
 * 판 하나에서 내 장부가 얼마나 바뀌었나 — 목록 카드 `myNetTransfer`(point-ledger 계약 §7-1)·상세 `myTransfers`(§6)의 **한 규칙**.
 *
 * 🔴 값이 나가는 판 = **종료(COMPLETED)된 포인트 판**뿐이다. TEXT·종료 전은 값이 없다(카드 null / 상세 []).
 * 금액은 원장(내 `BET_TRANSFER` 행)에서만 읽는다 — 분배를 다시 계산하지 않는다.
 */
private fun Challenge.hasLedgerResult(): Boolean = bet is Bet.Point && status == ChallengeStatus.COMPLETED

/**
 * §7-1 — [challenges] 중 종료된 포인트 판의 id → 내 `BET_TRANSFER` 합(흐름이 없으면 0). 그 밖의 판은 키가 없다(= null).
 * 쿼리 1회(대상이 없으면 0회).
 */
fun PointRepository.myNetTransfers(userId: Long, challenges: Collection<Challenge>): Map<Long, Long> {
    val ids = challenges.filter { it.hasLedgerResult() }.mapNotNull { it.id }
    if (ids.isEmpty()) return emptyMap()
    val sums = netTransfersOf(userId, ids)
    return ids.associateWith { sums[it] ?: 0L }
}

/**
 * §6 — 이 판에서 나와 돈이 오간 사람과 **내 관점 ±**(내 `BET_TRANSFER` 행 그대로), 문서 순서(신청자 → 초대 순).
 * 종료된 포인트 판이 아니면 빈 목록.
 *
 * @return (상대 userId, 금액) 목록
 */
fun PointRepository.myTransfersOf(userId: Long, challenge: Challenge): List<Pair<Long, Long>> {
    if (!challenge.hasLedgerResult()) return emptyList()
    val challengeId = challenge.id ?: return emptyList()
    val order = challenge.participants.map { it.userId }
    return findLedgerByChallenge(challengeId)
        .filter { it.userId == userId && it.reason == PointReason.BET_TRANSFER }
        .map { checkNotNull(it.counterpartyUserId) { "BET_TRANSFER 는 상대방이 있다 (id=${it.id})" } to it.amount }
        .sortedBy { (counterparty, _) -> order.indexOf(counterparty) }
}
