package com.lwg.challenge.domain.challenge

/** 내기 종류 — wire/DB 값 그대로 (`challenges.bet_type`, 계약 §0.2). */
enum class BetType { TEXT, POINT }

/**
 * 챌린지의 내기 (point-bet, 계약 §0.2).
 *
 * wire/DB 는 `betType`·`betContent`·`betPoint` 세 필드를 평탄하게 갖지만, 도메인에서는 "둘 중 하나만 있다" 를
 * 타입으로 강제한다 — `TEXT ∧ betPoint` 같은 불가능한 조합이 모델에 존재할 수 없다.
 *
 * 문구 길이(1~100) 검증은 서비스(`requireLength`)가 한다 — 사용자 문구가 서비스 소유라서.
 */
sealed interface Bet {
    val type: BetType

    /** 텍스트 내기 — 기존 `betContent`. */
    data class Text(val content: String) : Bet {
        override val type: BetType get() = BetType.TEXT

        init {
            require(content.isNotBlank()) { "TEXT 내기 문구는 비어 있을 수 없다" }
        }
    }

    /** 포인트 내기 — 1인당 [amount] 포인트(P5 전원 같은 금액). */
    data class Point(val amount: Long) : Bet {
        override val type: BetType get() = BetType.POINT

        init {
            require(amount >= 1) { "betPoint 는 1 이상: $amount" }
        }
    }
}
