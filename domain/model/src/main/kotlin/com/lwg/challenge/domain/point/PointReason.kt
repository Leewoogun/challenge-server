package com.lwg.challenge.domain.point

/**
 * 포인트 원장 사유 (point-bet, 계약 §9 `point_ledger.reason`).
 *
 * - [BET_LOCK] 만 음수, 그 외는 양수다 ([PointLedgerEntry] 불변식).
 * - [SIGNUP_GRANT]·[MIGRATION_GRANT] 만 챌린지와 무관하다(`challenge_id IS NULL`).
 */
enum class PointReason {
    /** 신규 가입 지급 (P1). */
    SIGNUP_GRANT,

    /** V17 마이그레이션 시 기존 가입자 지급 (P1). */
    MIGRATION_GRANT,

    /** 서명 시 판돈 차감. */
    BET_LOCK,

    /** 파기·취소·만료·탈퇴 시 서명자 환불. */
    BET_REFUND,

    /** 정산 지급 (P8·P9). */
    BET_PAYOUT,
    ;

    /** 챌린지에 묶이지 않는 지급 사유인가. */
    val isGrant: Boolean get() = this == SIGNUP_GRANT || this == MIGRATION_GRANT
}
