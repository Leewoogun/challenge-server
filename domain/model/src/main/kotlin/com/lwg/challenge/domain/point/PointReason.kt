package com.lwg.challenge.domain.point

/**
 * 포인트 원장 사유 (point-bet 계약 §9 · point-ledger spec "데이터 구조", `point_ledger.reason`).
 *
 * 부호·챌린지·상대방 규칙은 [PointLedgerEntry] 불변식과 DB CHECK(V19)가 같은 규칙으로 지킨다:
 * - 부호: [BET_LOCK] 음수 · [isSigned] 사유는 ±(0 금지) · 그 외 양수
 * - `challenge_id IS NULL` ⇔ [isChallengeBound] 가 아니다
 * - `counterparty_user_id IS NOT NULL` ⇔ [hasCounterparty]
 */
enum class PointReason {
    /** 신규 가입 지급 (L2 — 100,000). */
    SIGNUP_GRANT,

    /** V17 마이그레이션 시 기존 가입자 지급 (V19 에서 100,000 으로 보정). */
    MIGRATION_GRANT,

    /** 서명 시 판돈 차감. */
    BET_LOCK,

    /** 시작 전 파기·취소·만료·탈퇴 시 서명자 환불. */
    BET_REFUND,

    /**
     * 🔴 레거시 — 더 쓰지 않는다(point-ledger 계약 §9). point-bet 의 정산 지급이었고 상대방을 복원할 수 없어
     * V19 이전 개발 DB 행만 남는다. 읽기(원장 조회)를 위해 enum 에 남겨 둔다.
     */
    BET_PAYOUT,

    /** 판 종료 — 서명자 전원 묶임 해제(+betPoint). */
    BET_RELEASE,

    /** 판 종료 — 낸 사람 → 받는 사람(L5). 받는 사람 +x / 낸 사람 −x, 상대방 = 서로. */
    BET_TRANSFER,

    /** "받았어요" 확정(L7). 받은 사람 −m / 준 사람 +m, 상대방 = 서로. */
    SETTLE,

    /** 탈퇴로 받을 돈 포기(L12). 탈퇴자 −m / 상대 +m, 상대방 = 서로. */
    FORFEIT,
    ;

    /** 지급 사유 — 사용자당 1회(부분 유니크 `uq_point_ledger_grant`). */
    val isGrant: Boolean get() = this == SIGNUP_GRANT || this == MIGRATION_GRANT

    /** 챌린지에 묶인 사유인가(`challenge_id` 필수). 지급·정산·포기만 챌린지와 무관하다. */
    val isChallengeBound: Boolean get() = !isGrant && this != SETTLE && this != FORFEIT

    /** 친구 장부에 영향을 주는 사유 — 상대방(`counterparty_user_id`) 필수, 금액 ±. */
    val hasCounterparty: Boolean get() = this == BET_TRANSFER || this == SETTLE || this == FORFEIT

    /** 금액 부호가 ± 인 사유(0 금지). [hasCounterparty] 와 같은 집합이다. */
    val isSigned: Boolean get() = hasCounterparty

    /**
     * 🔴 L19 — 이 사유의 **차감(음수)** 은 조건부 `PointRepository.change` 로 쓸 수 없고 전용 메서드로만 쓴다:
     * - [SETTLE] 받는 쪽 −m → `debitSettleReceiver`(무조건 — 잔액이 0 이상에서 음수로 내려갈 수 있는 **유일한** 경로)
     * - [BET_TRANSFER] 낸 쪽 −x → `debitTransferPayer`(새로 음수가 되지 않는다는 조건 — 이미 음수인 사람도 판정이 실패하지 않게)
     *
     * 그 외 사유의 차감([BET_LOCK]·[FORFEIT])은 `change` 의 조건(`points + d ≥ 0`)을 그대로 탄다. 증가는 어느 사유든 `change`.
     */
    val hasDedicatedDebit: Boolean get() = this == SETTLE || this == BET_TRANSFER
}
