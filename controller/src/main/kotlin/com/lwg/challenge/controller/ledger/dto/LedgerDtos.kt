package com.lwg.challenge.controller.ledger.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.lwg.challenge.controller.common.BaseResponse
import com.lwg.challenge.controller.common.WIRE_DATE
import com.lwg.challenge.controller.common.WIRE_DATETIME
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.service.ledger.LedgerEntryType
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * point-ledger 계약 §1~§4 wire shape. 금액은 전부 서버 계산값(JSON number) — 앱은 계산하지 않는다.
 * 장부 금액 부호: 양수 = 내가 받을 돈, 음수 = 내가 줄 돈.
 */
private const val CONFIRM_AMOUNT_DOC = "\"받았어요\" 를 누르면 확정될 금액(L9 — 미확정 보냈어요가 있고 그 금액 ≤ 받을 돈이면 그 금액, " +
    "아니면 현재 전액). balance ≤ 0 이면 null. 앱은 버튼 금액과 §4 expectedAmount 에 이 값을 그대로 쓴다"
private const val REMAINING_DOC = "확정 뒤 장부에 남는 금액(= balance − confirmAmount, 0 이상). confirmAmount 가 null 이면 null"
private const val POINTS_AFTER_DOC = "\"받았어요\" 로 confirmAmount 를 확정한 뒤의 내 포인트 잔액(= 지금 잔액 − confirmAmount, 서버 계산). " +
    "음수일 수 있다(L19 — 확정은 허용, 음수인 동안 포인트 판 불가). confirmAmount 가 null 이면 null. 확인 다이얼로그용 — 앱은 빼지 않는다"
private const val SENT_DOC = "줄 돈 쪽이 \"보냈어요\" 한 미확정 금액(양쪽에게 보인다). 누가 보냈는지는 balance 부호(음수 = 내가 보냄). 없으면 null"

@Schema(description = "계약 §0 friend 객체 — 탈퇴자 닉네임은 익명화 값 그대로")
data class LedgerFriendDto(
    @field:Schema(example = "42")
    val userId: Long,
    @field:Schema(example = "민수")
    val nickname: String,
    @field:Schema(nullable = true)
    val profileImageUrl: String?,
)

// ─── §1 GET /api/v1/ledger ─────────────────────────────────────

@Schema(description = "친구별 장부 목록")
data class LedgerListResponse(
    val data: LedgerListData,
) : BaseResponse()

data class LedgerListData(
    @field:Schema(example = "32000", description = "Σ 양수 balance (0 이상)")
    val receivableTotal: Long,
    @field:Schema(example = "5000", description = "Σ |음수 balance| (0 이상)")
    val payableTotal: Long,
    @field:Schema(description = "balance ≠ 0 인 친구만. 서버 정렬(할 일 있는 줄 → |balance| 큰 순 → userId 오름차순) — 앱은 다시 정렬하지 않는다")
    val items: List<LedgerItemDto>,
)

data class LedgerItemDto(
    val friend: LedgerFriendDto,
    @field:Schema(example = "-5000", description = "내 관점 장부. 0 이 아닌 것만")
    val balance: Long,
    @field:Schema(example = "5000", nullable = true, description = SENT_DOC)
    val sentAmount: Long?,
    @field:Schema(example = "2026-12-14 15:20:00", nullable = true, description = "KST. sentAmount 와 함께 null")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val sentAt: LocalDateTime?,
    @field:Schema(example = "30000", nullable = true, description = CONFIRM_AMOUNT_DOC)
    val confirmAmount: Long?,
    @field:Schema(example = "0", nullable = true, description = REMAINING_DOC)
    val remainingAfterConfirm: Long?,
    @field:Schema(example = "-20000", nullable = true, description = POINTS_AFTER_DOC)
    val pointsAfterConfirm: Long?,
)

// ─── §2 GET /api/v1/friends/{friendId}/ledger ─────────────────

@Schema(description = "친구별 장부 + 내역(커서)")
data class FriendLedgerResponse(
    val data: FriendLedgerData,
) : BaseResponse()

/** 🔴 불변식 `isPageEnd == (nextLedgerEntryId == null)` — 서비스 `FriendLedgerPageView` 한 출처에서 만든다. */
data class FriendLedgerData(
    val friend: LedgerFriendDto,
    @field:Schema(example = "30000", description = "내 관점 장부. 0 이어도 200(빈 장부)")
    val balance: Long,
    @field:Schema(nullable = true, description = SENT_DOC)
    val sentAmount: Long?,
    @field:Schema(nullable = true, description = "KST. sentAmount 와 함께 null")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val sentAt: LocalDateTime?,
    @field:Schema(nullable = true, description = CONFIRM_AMOUNT_DOC)
    val confirmAmount: Long?,
    @field:Schema(nullable = true, description = REMAINING_DOC)
    val remainingAfterConfirm: Long?,
    @field:Schema(nullable = true, description = POINTS_AFTER_DOC)
    val pointsAfterConfirm: Long?,
    @field:Schema(description = "이 친구가 상대방인 내 원장 행, ledgerEntryId DESC. 이 행들 전체의 합 = balance")
    val entries: List<LedgerEntryDto>,
    @field:Schema(example = "860", nullable = true, description = "다음 페이지 첫 항목의 id(포함 경계). isPageEnd=true 이면 null")
    val nextLedgerEntryId: Long?,
    @field:Schema(example = "false")
    val isPageEnd: Boolean,
)

data class LedgerEntryDto(
    @field:Schema(example = "877", description = "내 원장 행 id(커서 기준)")
    val ledgerEntryId: Long,
    @field:Schema(example = "CHALLENGE", allowableValues = ["CHALLENGE", "SETTLE", "FORFEIT"])
    val type: LedgerEntryType,
    @field:Schema(example = "3334", description = "내 관점 ±")
    val amount: Long,
    @field:Schema(example = "2026-12-14 00:05:12", description = "KST")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val createdAt: LocalDateTime,
    @field:Schema(nullable = true, description = "CHALLENGE 일 때만. SETTLE·FORFEIT 는 null")
    val challenge: LedgerChallengeDto?,
)

data class LedgerChallengeDto(
    @field:Schema(example = "12")
    val challengeId: Long,
    @field:Schema(example = "운동 1시간", description = "내 미션 그대로 — 서버에서 자르지 않는다(앱이 1줄 말줄임)")
    val title: String,
    @field:Schema(example = "2026-12-13")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATE)
    val challengeDate: LocalDate,
    @field:Schema(example = "10000")
    val betPoint: Long,
    @field:Schema(example = "WIN", description = "non-null, WIN·LOSE·DRAW·BOTH_LOSE 4종뿐")
    val myOutcome: Outcome,
)

// ─── §3 POST /api/v1/friends/{friendId}/settlement/sent ─────────

@Schema(description = "보냈어요 결과 — 내 관점(balance 음수)")
data class SettlementSentResponse(
    val data: SettlementSentData,
) : BaseResponse()

data class SettlementSentData(
    @field:Schema(example = "-5000")
    val balance: Long,
    @field:Schema(example = "5000", nullable = true, description = "기록된 보냈어요 금액 = 그 시점 |balance|")
    val sentAmount: Long?,
    @field:Schema(example = "2026-12-14 15:20:00", nullable = true)
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val sentAt: LocalDateTime?,
)

// ─── §4 POST /api/v1/friends/{friendId}/settlement/confirm ──────

@Schema(description = "받았어요 요청")
data class ConfirmSettlementBody(
    @field:Schema(example = "30000", description = "§1·§2 의 confirmAmount 그대로. 없음·1 미만 → 700, 서버 금액과 다르면 705")
    val expectedAmount: Long? = null,
)

@Schema(description = "받았어요 결과 — 확정 뒤 상태. 앱은 재조회 없이 갱신한다")
data class SettlementConfirmResponse(
    val data: SettlementConfirmData,
) : BaseResponse()

data class SettlementConfirmData(
    @field:Schema(example = "30000", description = "이번에 확정된 금액")
    val settledAmount: Long,
    @field:Schema(example = "2000", description = "확정 뒤 남은 내 관점 장부(L9)")
    val balance: Long,
    @field:Schema(nullable = true, description = "언제나 null — 확정으로 미확정 보냈어요가 닫혔다")
    val sentAmount: Long?,
    @field:Schema(nullable = true, description = "언제나 null")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val sentAt: LocalDateTime?,
    @field:Schema(nullable = true, description = "확정 뒤 받을 돈이 남았으면 그 전액, 아니면 null")
    val confirmAmount: Long?,
    @field:Schema(nullable = true, description = "확정 뒤 기준으로 다음 confirmAmount 를 확정하면 될 내 포인트 잔액(음수 가능, L19). confirmAmount 가 null 이면 null")
    val pointsAfterConfirm: Long?,
)
