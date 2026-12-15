package com.lwg.challenge.domain.point

import java.time.LocalDateTime

/**
 * 포인트 원장 1행 (point-bet · point-ledger, `point_ledger`). append-only — 갱신 경로가 없다.
 *
 * 불변식(DB CHECK V19 와 같다):
 * - [PointReason.BET_LOCK] ⇒ `amount < 0` · [PointReason.isSigned] ⇒ `amount ≠ 0` · 그 외 ⇒ `amount > 0`
 * - `challengeId != null` ⇔ [PointReason.isChallengeBound]
 * - `counterpartyUserId != null` ⇔ [PointReason.hasCounterparty], 자기 자신은 상대방이 될 수 없다
 *
 * 사용자 잔액 `users.points = Σ amount` 가 시스템 불변식이다.
 */
data class PointLedgerEntry(
    val id: Long?,
    val userId: Long,
    /** 관련 챌린지. 챌린지 행이 물리 삭제돼도 남는다(FK 없음, 계약 §9). */
    val challengeId: Long?,
    val reason: PointReason,
    val amount: Long,
    val createdAt: LocalDateTime,
    /** 친구 장부의 상대방(point-ledger L15). `BET_TRANSFER`·`SETTLE`·`FORFEIT` 에만 있다. */
    val counterpartyUserId: Long? = null,
) {
    init {
        val signOk = when {
            reason == PointReason.BET_LOCK -> amount < 0
            reason.isSigned -> amount != 0L
            else -> amount > 0
        }
        require(signOk) { "원장 금액 부호가 사유와 맞지 않는다: reason=$reason, amount=$amount" }
        require((challengeId != null) == reason.isChallengeBound) {
            "챌린지 사유만 challengeId 가 있다: reason=$reason, challengeId=$challengeId"
        }
        require((counterpartyUserId != null) == reason.hasCounterparty) {
            "상대방은 BET_TRANSFER·SETTLE·FORFEIT 에만 있다: reason=$reason, counterpartyUserId=$counterpartyUserId"
        }
        require(counterpartyUserId != userId) { "자기 자신은 상대방이 될 수 없다: userId=$userId" }
    }
}
