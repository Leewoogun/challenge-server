package com.lwg.challenge.domain.point

import java.time.LocalDateTime

/**
 * 포인트 원장 1행 (point-bet, `point_ledger`). append-only — 갱신 경로가 없다.
 *
 * 불변식(DB CHECK 와 같다):
 * - [PointReason.BET_LOCK] ⇒ `amount < 0`, 그 외 ⇒ `amount > 0`
 * - `challengeId == null` ⇔ 지급 사유([PointReason.isGrant])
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
) {
    init {
        require(if (reason == PointReason.BET_LOCK) amount < 0 else amount > 0) {
            "원장 금액 부호가 사유와 맞지 않는다: reason=$reason, amount=$amount"
        }
        require((challengeId == null) == reason.isGrant) {
            "지급 사유만 challengeId 가 없다: reason=$reason, challengeId=$challengeId"
        }
    }
}
