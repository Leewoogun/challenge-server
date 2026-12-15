package com.lwg.challenge.domain.notification

/**
 * 알림 종류. `notifications.type` (`VARCHAR(30)`) 에 **enum name 그대로** 저장된다.
 *
 * push-fcm 계약 §0.6 에서 V1__init.sql 주석의 7종을 재정의한 결과다. 실제 정정은
 * `V8__notification_type_recomment.sql` 이 `COMMENT ON COLUMN` 으로 수행했고,
 * `CHALLENGE_FORFEITED` 추가분은 `V12__challenge_forfeit.sql` 이 같은 방식으로 이어받는다
 * (둘 다 DML 0건). 🔴 **어휘를 바꾸면 최신 마이그레이션의 주석도 함께 고쳐라** —
 * [NotificationTypeTest] 가 두 목록의 일치를 고정한다.
 *
 * ## `SIGN_REQUEST` 가 없는 이유
 *
 * `soul-oath` 에서 **수락과 서명을 원자 요청으로 묶었다.** 그래서 *"수락은 했고 서명은 안 한"*
 * 상태가 존재하지 않는다. 부를 대상이 없는 알림이라 타입 자체를 폐기했다.
 * ⚠️ 되살리려면 먼저 그 상태를 다시 만들어야 한다 — 이름만 추가하면 영원히 발송되지 않는다.
 *
 * ## 왜 미구현 타입까지 지금 선언하는가
 *
 * 이 enum 은 **어휘(vocabulary)** 이지 구현 목록이 아니다. DB 컬럼 주석이 전체 어휘를 나열하므로
 * 둘이 어긋나면 주석이 다시 낡는다 — 정확히 이번에 고친 문제다. [NotificationTypeTest] 가
 * 폐기된 이름 부재 + V8 주석과의 목록 일치를 고정한다.
 *
 * 참고로 컬럼은 `VARCHAR(30)` 이고 가장 긴 이름이 `CHALLENGE_FORFEITED`(19자) 라 여유가 있다.
 *
 * | 타입 | 수신자 | 트리거 | 상태 |
 * |---|---|---|---|
 * | [CHALLENGE_REQUEST] | 상대 (그룹: 초대받은 각자) | `POST /challenges` | push-fcm 범위 |
 * | [CHALLENGE_ACCEPTED] | 신청자 (그룹: 행동한 사람·거절자 뺀 전원, G11) | `POST /challenges/{id}/accept` | push-fcm 범위 (신규) |
 * | [CHALLENGE_REJECTED] | 신청자 (그룹: 〃) | `POST /challenges/{id}/reject` | push-fcm 범위 (신규) |
 * | [CHALLENGE_FORFEITED] | **이긴 쪽** (그룹: 기권자 뺀 서명자 전원) | `POST /challenges/{id}/forfeit` | challenge-forfeit (신규) |
 * | [CHALLENGE_STARTED] | 서명한 다른 참가자 + 응답 안 해 빠진 사람 | `POST /challenges/{id}/start` | group-challenge (신규) |
 * | [REMIND] | 양측 | 마감 1시간 전 배치 | 인증 feature 대기 |
 * | [OPPONENT_VERIFIED] | 상대 | 인증 제출 | 인증 feature 대기 |
 * | [RESULT] | 양측 | 자정 판정 배치 | 판정 feature 대기 |
 * | [TAUNT] | 상대 | 도발 전송 | 도발 feature 대기 |
 * | [FRIEND_REQUEST] | 수신자 | 친구 요청 | 후속 |
 * | [SETTLEMENT_SENT] | 받을 사람 | `POST /friends/{id}/settlement/sent` | point-ledger (신규) |
 * | [SETTLEMENT_CONFIRMED] | 준 사람 | `POST /friends/{id}/settlement/confirm` | point-ledger (신규) |
 *
 * ## 🔴 `reference_id` 가 챌린지가 아닌 타입 — [referencesFriend]
 *
 * 정산 2종은 `reference_id` = **상대 userId** 다(point-ledger 계약 §8). FCM data 키도 `challengeId` 가 아니라 `friendId`,
 * 트레이 태그는 `ledger-{id}` 다 — 발송기(`FcmNotificationSender`)가 이 프로퍼티로 분기한다.
 */
enum class NotificationType {

    /** 챌린지 신청이 도착했다. 수신자 = 상대. */
    CHALLENGE_REQUEST,

    /** 상대가 수락(=서명)했다. 수신자 = 신청자. */
    CHALLENGE_ACCEPTED,

    /** 상대가 거절했다. 수신자 = 신청자. */
    CHALLENGE_REJECTED,

    /**
     * 상대가 **기권**했다. 수신자 = **기권당한 쪽(= 이긴 쪽)**. `reference_id` = challengeId.
     *
     * ⚠️ 탭 목적지가 **두 경로에서 다르고, 그게 의도다** (사용자 결정 2026-09-05):
     * 푸시 트레이는 챌린지 상세로 가고, **알림 목록 화면에서는 이동하지 않는다**
     * (가리키는 챌린지가 `COMPLETED` 라 `referencePending = false` — notification-list 2차 규칙).
     */
    CHALLENGE_FORFEITED,

    /**
     * 신청자가 "지금 시작"(G9)을 눌러 챌린지가 시작됐다 (group-challenge). 수신자 = 서명한 다른 참가자 +
     * 응답하지 않아 빠진 사람(문구가 갈린다 — `NotificationMessages`). 3명 이상 `CONTINUE` 에서만 생긴다.
     */
    CHALLENGE_STARTED,

    /** 마감이 임박했다. 수신자 = 양측. 인증 feature 에서 발송이 붙는다. */
    REMIND,

    /** 상대가 인증을 제출했다. 인증 feature 에서 발송이 붙는다. */
    OPPONENT_VERIFIED,

    /** 승패가 판정됐다. 수신자 = 양측. 판정 배치 feature 에서 발송이 붙는다. */
    RESULT,

    /** 도발 메시지가 도착했다. 도발 feature 에서 발송이 붙는다. */
    TAUNT,

    /** 친구 요청이 도착했다. */
    FRIEND_REQUEST,

    /**
     * 줄 돈이 있는 친구가 "보냈어요" 를 눌렀다 (point-ledger 계약 §3·§8). 수신자 = 받을 사람.
     * `reference_id` = **보낸 사람 userId** (챌린지 id 가 아니다).
     */
    SETTLEMENT_SENT,

    /**
     * 받을 돈이 있던 친구가 "받았어요" 로 확정했다 (point-ledger 계약 §4·§8). 수신자 = 준 사람.
     * `reference_id` = **받은 사람 userId** (챌린지 id 가 아니다).
     */
    SETTLEMENT_CONFIRMED,
    ;

    /**
     * `reference_id` 가 챌린지가 아니라 **친구 userId** 인 타입(정산 알림). 앱은 type 으로 분기해 `/friends/{id}/ledger` 로 간다.
     * FCM data 키 `friendId`·태그 `ledger-{id}` 의 근거다(계약 §8).
     */
    val referencesFriend: Boolean
        get() = this == SETTLEMENT_SENT || this == SETTLEMENT_CONFIRMED
}
