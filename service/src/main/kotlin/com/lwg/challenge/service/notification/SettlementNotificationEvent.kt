package com.lwg.challenge.service.notification

import com.lwg.challenge.domain.notification.NotificationType

/**
 * 정산 "보냈어요"/"받았어요" 로 알림이 필요해졌다는 사실 (point-ledger 계약 §3·§4·§8).
 *
 * `LedgerService` 가 트랜잭션 **안**에서 발행하고 [NotificationDispatcher] 가 커밋 **후**에 받는다 —
 * [ChallengeNotificationEvent] 와 같은 배관이다(롤백되면 발송 없음, 발송 실패가 정산을 되돌리지 않음).
 *
 * @param recipientId 받는 사람 — SENT 면 받을 사람, CONFIRMED 면 준 사람
 * @param actorId 행동한 사람 = 알림 목록 `referenceId`(친구 userId) = FCM data `friendId`
 * @param type [NotificationType.SETTLEMENT_SENT] 또는 [NotificationType.SETTLEMENT_CONFIRMED]
 * @param amount 문구의 금액(보냈어요 금액 / 확정 금액)
 */
data class SettlementNotificationEvent(
    val recipientId: Long,
    val actorId: Long,
    val type: NotificationType,
    val amount: Long,
) {
    init {
        require(type.referencesFriend) { "정산 알림 타입이 아니다: $type" }
    }
}
