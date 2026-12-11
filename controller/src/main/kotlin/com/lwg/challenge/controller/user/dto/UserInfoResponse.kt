package com.lwg.challenge.controller.user.dto

import com.lwg.challenge.controller.common.BaseResponse
import io.swagger.v3.oas.annotations.media.Schema

/**
 * GET /api/v1/users/me 응답 (api-contract-user-info §1, point-bet §1).
 *
 * BaseResponse 패턴: 성공 시 error=false, code=200, data 에 본인 정보 5 필드.
 */
data class UserInfoResponse(
    val data: UserInfoData,
) : BaseResponse()

data class UserInfoData(
    val id: Long,
    val kakaoId: Long,
    val nickname: String,
    val profileImageUrl: String?,
    /**
     * 현재 포인트 잔액(point-bet §1). 묶인 포인트(진행·대기 중 POINT 판의 내 몫)는 이미 빠져 있다.
     * 🔴 서버 원장 합계 — 앱은 화면 간에 로컬로 더하고 빼지 않고, 생성·수락·취소·기권 뒤(성공·실패 모두) 다시 조회한다.
     */
    @field:Schema(
        example = "1000000",
        description = "현재 포인트 잔액(JSON number, non-null). 묶인 포인트는 이미 빠져 있다. 변동 뒤엔 다시 조회한다",
    )
    val points: Long,
)
