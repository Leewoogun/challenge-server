package com.lwg.challenge.domain.point

import java.time.LocalDateTime

/**
 * 정산 이력 1행 (point-ledger 계약 §3·§4, `point_settlements` V19). **장부의 원본이 아니다** — 원본은 원장 `SETTLE` 두 줄이다.
 *
 * 한 행 = 한 번의 정산 시도:
 * - "보냈어요"(§3) → [sentAt]·[amount] 를 쓴 **미확정** 행([confirmedAt] null)
 * - "받았어요"(§4) → 미확정 행에 [confirmedAt] + 확정 금액. "보냈어요" 없이 확정하면 [sentAt] null 인 확정 행
 *
 * 쌍당 미확정은 방향과 무관하게 최대 1건이다(DB 부분 유니크 `uq_point_settlements_open_pair` — LEAST/GREATEST).
 *
 * @property payerId 줄 돈이 있던 쪽(보낸 사람)
 * @property receiverId 받을 돈이 있던 쪽
 */
data class LedgerSettlement(
    val id: Long?,
    val payerId: Long,
    val receiverId: Long,
    /** 미확정이면 "보냈어요" 시점 금액, 확정이면 확정 금액. 1 이상. */
    val amount: Long,
    val sentAt: LocalDateTime?,
    val confirmedAt: LocalDateTime?,
) {
    init {
        require(amount >= 1) { "정산 금액은 1 이상: $amount" }
        require(payerId != receiverId) { "보낸 사람과 받는 사람이 같다: $payerId" }
        require(sentAt != null || confirmedAt != null) { "미확정 행은 보냈어요로만 생긴다 (sentAt·confirmedAt 둘 다 null)" }
    }

    val isOpen: Boolean get() = confirmedAt == null
}
