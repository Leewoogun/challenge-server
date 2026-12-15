package com.lwg.challenge.controller.user.dto

import com.lwg.challenge.controller.common.BaseResponse
import com.lwg.challenge.controller.ledger.dto.LedgerFriendDto
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.service.user.WithdrawalBlocker
import io.swagger.v3.oas.annotations.media.Schema

/** GET /api/v1/users/me/withdrawal-check 응답 (point-ledger 계약 §5.1). 앱은 이 응답으로 탈퇴 화면을 나눈다. */
@Schema(description = "탈퇴 전 확인 — 차단 사유·줄 돈·진행 중 포인트 판·받을 돈")
data class WithdrawalCheckResponse(
    val data: WithdrawalCheckData,
) : BaseResponse()

data class WithdrawalCheckData(
    @field:Schema(example = "false", description = "blockers 가 비었으면 true")
    val canWithdraw: Boolean,
    @field:Schema(
        description = "서버가 정한 차단 사유 — PAYABLE(줄 돈, L11) · POINT_GAME_IN_PROGRESS(서명한 대기·진행 포인트 판, L13). " +
            "둘 다 가능, 없으면 []. 받을 돈은 차단이 아니라 포기 확인(L12)이라 넣지 않는다",
    )
    val blockers: List<WithdrawalBlocker>,
    @field:Schema(description = "줄 돈 — amount 는 양수. 금액 큰 순 → userId 오름차순")
    val payables: List<WithdrawalAmountDto>,
    @field:Schema(description = "내가 서명한 PENDING·IN_PROGRESS 포인트 판, challengeId DESC")
    val activePointChallenges: List<ActivePointChallengeDto>,
    @field:Schema(description = "받을 돈 — 탈퇴하면 포기된다(forfeitReceivables=true). 금액 큰 순 → userId 오름차순")
    val receivables: List<WithdrawalAmountDto>,
    @field:Schema(example = "30000", description = "Σ receivables.amount (0 이상)")
    val receivableTotal: Long,
)

data class WithdrawalAmountDto(
    val friend: LedgerFriendDto,
    @field:Schema(example = "5000", description = "양수")
    val amount: Long,
)

data class ActivePointChallengeDto(
    @field:Schema(example = "12")
    val challengeId: Long,
    @field:Schema(example = "운동 1시간", description = "내 미션 그대로(친구별 장부 §2 title 과 같은 서버 문자열)")
    val title: String,
    @field:Schema(example = "IN_PROGRESS", allowableValues = ["PENDING", "IN_PROGRESS"], description = "PENDING = 시작 대기")
    val status: ChallengeStatus,
)
