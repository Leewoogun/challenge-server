package com.lwg.challenge.domain.point

/** 포인트 정책 상수 (point-bet · point-ledger). */
object PointPolicy {
    /**
     * 가입 지급액 (point-ledger L2 — 1P = 1원, 한 사람의 최대 손실 = 이 값). point-bet P1 의 1,000,000 을 개정했다.
     * 신규 가입(`SIGNUP_GRANT`)과 기존 가입자 지급(`MIGRATION_GRANT`, V19 보정)이 같은 값이다.
     * ⚠️ `V19__point_ledger.sql` 의 리터럴 `100000` 과 같은 값 — 한쪽을 바꾸면 다른 쪽도 본다.
     */
    const val SIGNUP_GRANT_AMOUNT: Long = 100_000L
}
