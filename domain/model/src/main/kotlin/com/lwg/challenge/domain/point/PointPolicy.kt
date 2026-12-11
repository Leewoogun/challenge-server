package com.lwg.challenge.domain.point

/** 포인트 정책 상수 (point-bet). */
object PointPolicy {
    /**
     * 가입 지급액 (P1). 신규 가입(`SIGNUP_GRANT`)과 기존 가입자 마이그레이션(`MIGRATION_GRANT`)이 같은 값이다.
     * ⚠️ `V17__point_bet.sql` 의 리터럴 `1000000` 과 같은 값 — 한쪽을 바꾸면 다른 쪽도 본다.
     */
    const val SIGNUP_GRANT_AMOUNT: Long = 1_000_000L
}
