package com.lwg.challenge.domain.point

import java.time.LocalDateTime

/**
 * 친구 한 명과의 장부 상태 — **한 사람(viewer) 관점** (point-ledger 계약 §1·§2·§4).
 *
 * 금액은 전부 서버 계산값이다(앱은 계산하지 않는다). L9 를 적용하는 곳이 이 파일 한 곳이다 — 목록(§1)·친구별 장부(§2)·
 * 확정(§4)이 같은 함수([of])로 `confirmAmount` 를 정해, 앱이 받은 `confirmAmount` 를 `expectedAmount` 로 그대로 보내면
 * 서버 금액과 같아진다.
 *
 * @property balance 내 관점 장부. 양수 = 받을 돈, 음수 = 줄 돈
 * @property sentAmount 줄 돈 쪽이 "보냈어요" 한 **미확정** 금액 — 지금 방향과 맞는 것만([validOpen]). 없으면 null
 * @property sentAt [sentAmount] 의 시각
 * @property confirmAmount "받았어요" 를 누르면 확정될 금액(L9). 받을 돈이 없으면(balance ≤ 0) null
 * @property remainingAfterConfirm 확정 뒤 장부에 남는 금액 = balance − confirmAmount(0 이상). confirmAmount 가 null 이면 null
 * @property pointsAfterConfirm 확정 뒤 **내 포인트 잔액** = 지금 잔액 − confirmAmount. **음수일 수 있다**(L19 — 확정은 허용).
 *   confirmAmount 가 null 이면 null. 확인 다이얼로그 "내 포인트가 −20,000 이 돼요…" 용(design) — 앱 뺄셈 금지
 */
data class FriendLedger(
    val friendId: Long,
    val balance: Long,
    val sentAmount: Long?,
    val sentAt: LocalDateTime?,
    val confirmAmount: Long?,
    val remainingAfterConfirm: Long?,
    val pointsAfterConfirm: Long?,
) {
    /**
     * 목록 정렬 ① "할 일 있는 줄"(계약 §1) — 받을 쪽은 상대의 미확정 "보냈어요" 가 있을 때(확인할 일),
     * 줄 쪽은 아직 "보냈어요" 를 안 했을 때(보낼 일).
     */
    val needsAction: Boolean
        get() = when {
            balance > 0 -> sentAmount != null
            balance < 0 -> sentAmount == null
            else -> false
        }

    companion object {
        /**
         * @param open 이 쌍의 미확정 정산 행(방향 무관 최대 1건). 방향이 지금 장부와 맞지 않으면 없는 것으로 본다.
         * @param viewerPoints viewer 의 지금 포인트 잔액(`users.points`) — [pointsAfterConfirm] 계산용. 음수일 수 있다(L19)
         */
        fun of(viewerId: Long, friendId: Long, balance: Long, open: LedgerSettlement?, viewerPoints: Long): FriendLedger {
            val sent = validOpen(viewerId, friendId, balance, open)
            val confirmAmount = if (balance > 0) {
                // L8·L9 — 보냈어요가 있고 그 금액 ≤ 받을 돈이면 그 금액, 아니면 현재 전액(낡은 보냈어요는 무시).
                sent?.amount?.takeIf { it <= balance } ?: balance
            } else {
                null
            }
            return FriendLedger(
                friendId = friendId,
                balance = balance,
                sentAmount = sent?.amount,
                sentAt = sent?.sentAt,
                confirmAmount = confirmAmount,
                remainingAfterConfirm = confirmAmount?.let { balance - it },
                // L10·L19 — 확정하면 받은 사람 −m. 음수여도 그대로 보여 준다(확정은 막지 않는다).
                pointsAfterConfirm = confirmAmount?.let { viewerPoints - it },
            )
        }

        /**
         * 미확정 행이 **지금 장부 방향**과 맞는가 — 보낸 사람(payer)이 지금 줄 돈이 있는 쪽이어야 한다.
         *
         * 🔴 장부 방향이 뒤집힌 낡은 행(예: 내가 줄 쪽일 때 보냈어요 → 판 결과로 내가 받을 쪽이 됨)은 여기서 걸러진다 —
         * 그 행이 "상대가 보냈대요" 로 둔갑하지 않는다. 행 자체는 다음 보냈어요(덮어쓰기)·받았어요(정리)가 처리한다
         * (`LedgerService` KDoc). 장부가 0 이면 어느 쪽도 줄 돈이 없어 언제나 null 이다.
         */
        fun validOpen(viewerId: Long, friendId: Long, balance: Long, open: LedgerSettlement?): LedgerSettlement? {
            if (open == null || !open.isOpen || open.sentAt == null) return null
            val debtor = when {
                balance < 0 -> viewerId
                balance > 0 -> friendId
                else -> return null
            }
            val creditor = if (debtor == viewerId) friendId else viewerId
            return open.takeIf { it.payerId == debtor && it.receiverId == creditor }
        }

        /**
         * 목록(§1) 정렬: ① 할 일 있는 줄 먼저 → ② |balance| 큰 순 → ③ friendId 오름차순. 앱은 다시 정렬하지 않는다.
         */
        val LIST_ORDER: Comparator<FriendLedger> =
            compareByDescending<FriendLedger> { it.needsAction }
                .thenByDescending { Math.abs(it.balance) }
                .thenBy { it.friendId }
    }
}
