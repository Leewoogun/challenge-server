package com.lwg.challenge.controller.challenge.dto

import com.lwg.challenge.domain.challenge.Bet

/**
 * 내기 3필드(point-bet api-contract §0.2) — 모든 응답이 `betType` / `betContent` / `betPoint` 를 이 이름으로 싣는다.
 *
 * 도메인은 sealed [Bet] 하나지만 와이어는 평평한 3필드다. 펼치는 규칙을 DTO 마다 손으로 쓰지 않도록 여기 한 곳에 둔다:
 * - `Bet.Text(content)` → `TEXT`, `content`, `null`
 * - `Bet.Point(amount)` → `POINT`, `null`, `amount`
 *
 * 🔴 이 프로젝트 Jackson 은 `NON_NULL` 이 없어 null 도 **키째** 나간다 — 앱 매퍼가 그 null 로 분기한다(§0.4).
 */

/** `TEXT` 면 내기 문구, `POINT` 면 null. */
val Bet.wireContent: String?
    get() = (this as? Bet.Text)?.content

/** `POINT` 면 1인당 건 금액, `TEXT` 면 null. */
val Bet.wirePoint: Long?
    get() = (this as? Bet.Point)?.amount

/** OpenAPI 설명 — 3필드의 null 의미(§0.4)를 모든 DTO 에 같은 문장으로 싣는다. */
object BetSchemaDoc {
    const val TYPE = "내기 종류. TEXT = 문구 내기, POINT = 포인트 내기"
    const val CONTENT = "TEXT 면 내기 문구(1~100자, non-null). POINT 면 null"
    const val POINT = "POINT 면 1인당 건 포인트(1 이상, non-null, JSON number). TEXT 면 null"
    const val MY_PAYOUT = "내가 받은 포인트(JSON number). TEXT 거나 정산 전이면 null, 정산 후엔 0 포함 non-null. " +
        "서버 확정값 — 앱이 분배를 계산하지 않는다"
}
