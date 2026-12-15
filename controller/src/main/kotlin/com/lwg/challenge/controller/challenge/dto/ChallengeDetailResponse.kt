package com.lwg.challenge.controller.challenge.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.lwg.challenge.controller.common.BaseResponse
import com.lwg.challenge.controller.common.WIRE_DATETIME
import com.lwg.challenge.domain.challenge.BetType
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.ParticipantResponse
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDateTime

/**
 * `GET /api/v1/challenges/{id}` 응답 (soul-oath).
 *
 * **요청자 기준(`me`/`opponent`)으로 뒤집어 준다.** 화면 문구가 전부 "나의 미션", "상대 서명"
 * 식이라 역할 기준으로 주면 앱이 `/users/me` 로 자기 역할을 알아낸 뒤 다시 뒤집어야 했다.
 * 홈 카드(`/challenges/active`)·받은 도전장과 같은 시점이다.
 *
 * 🔴 수락 전 맹세 화면(oath)도 이 응답을 쓴다. 그 화면을 여는 사람은 항상 받은 사람이라
 *    신청자가 `opponent` 로 나간다.
 */
@Schema(description = "챌린지 상세 + 계약서 + 참가자별 서명·인증·결과")
data class ChallengeDetailResponse(
    val data: ChallengeDetailData,
) : BaseResponse()

/**
 * 챌린지 상세 (group-challenge 계약 §2).
 *
 * 🔴 ①까지의 `me`/`opponent`/`myResult`/`forfeitedBy` 와 계약서 서명 4필드는 **삭제**됐다 — 전부
 * [participants] 의 칸이다. 같은 사실을 두 군데 두지 않는다(하위 호환 없음, 서버·앱 동시 배포).
 */
@Schema(description = "챌린지 상세")
data class ChallengeDetailData(
    @field:Schema(example = "7")
    val challengeId: Long,
    @field:Schema(example = "IN_PROGRESS")
    val status: ChallengeStatus,
    @field:Schema(example = "2026-08-03")
    val challengeDate: String,
    @field:Schema(example = "2026-08-04 00:00:00", description = "KST 기준")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val deadline: LocalDateTime,
    @field:Schema(example = "POINT", description = BetSchemaDoc.TYPE)
    val betType: BetType,
    @field:Schema(nullable = true, description = BetSchemaDoc.CONTENT)
    val betContent: String?,
    @field:Schema(example = "10000", nullable = true, description = BetSchemaDoc.POINT)
    val betPoint: Long?,
    @field:Schema(
        example = "30000",
        nullable = true,
        description = "현재 판돈 = SIGNED 수 × betPoint (JSON number). 그룹 대기 중엔 서명할수록 커진다. TEXT 면 null. " +
            "서버 확정값 — 앱이 참가자 수로 곱하지 않는다",
    )
    val pot: Long?,
    @field:Schema(
        nullable = true,
        example = "거절하거나 시작 전까지 응답하지 않은 사람은 빠지고, 남은 사람끼리 맹세를 지킨다.",
        description = "계약서 본문에 실린 규칙 문장(G3·G24) — 본문과 같은 출처의 같은 문자열. 본문에 없으면 null " +
            "(2명 챌린지 · 계약서 없는 옛 행). 생성 시 3명 이상이었으면 2명으로 줄어도 non-null. 앱은 non-null 일 때만 '거절 시' 행을 그린다",
    )
    val ruleSentence: String?,
    @field:Schema(
        nullable = true,
        example = "판돈은 이기거나 비긴 사람이 나눠 갖고, 그런 사람이 없으면 기권하지 않은 사람끼리 돌려받는다. 기권하면 건 포인트를 돌려받지 못한다.",
        description = "계약서 본문에 실린 정산 문장(point-bet P15) — 본문(contract.content)과 같은 출처의 같은 문자열. " +
            "betType == POINT ⟺ non-null (TEXT 면 null). 계약서 없는 옛 행이면 null(ruleSentence 와 같은 규칙)",
    )
    val settlementSentence: String?,
    @field:Schema(
        example = "false",
        description = "\"지금 시작\" 가능 여부 — 서버 판정(신청자 ∧ PENDING ∧ 마감 전 ∧ 서명 2명+ ∧ 대기 1명+). " +
            "앱은 조건을 다시 세우지 않는다",
    )
    val canStartNow: Boolean,
    @field:Schema(description = "나 → 신청자 → 초대 순. 거절자 포함 전원(2~5명)")
    val participants: List<ParticipantDto>,
    @field:Schema(nullable = true, description = "계약서가 없는 옛 행이면 null")
    val contract: ContractDto?,
    @field:Schema(
        description = "이 판에서 나와 돈이 오간 사람과 내 관점 ±(내 BET_TRANSFER 행 그대로, point-ledger §6). 문서 순서(신청자 → 초대 순). " +
            "포인트 판 종료(COMPLETED) 후에만, 그 외·TEXT 는 빈 배열 [](null 아님). 서버 확정값",
    )
    val myTransfers: List<TransferDto>,
)

@Schema(description = "이 판에서 나와 돈이 오간 한 사람 (point-ledger §6)")
data class TransferDto(
    val user: TransferUserDto,
    @field:Schema(example = "3334", description = "내 관점 ± — 양수 = 받을 돈, 음수 = 줄 돈")
    val amount: Long,
)

@Schema(description = "상대 — 계약 §0 friend 객체와 같은 모양")
data class TransferUserDto(
    @field:Schema(example = "42")
    val userId: Long,
    @field:Schema(example = "민수")
    val nickname: String,
    @field:Schema(nullable = true)
    val profileImageUrl: String?,
)

@Schema(description = "참가자 한 명")
data class ParticipantDto(
    @field:Schema(example = "42")
    val userId: Long,
    @field:Schema(example = "민수")
    val nickname: String,
    @field:Schema(nullable = true)
    val profileImageUrl: String?,
    @field:Schema(example = "false")
    val isMe: Boolean,
    @field:Schema(example = "true")
    val isChallenger: Boolean,
    @field:Schema(example = "SIGNED", allowableValues = ["SIGNED", "WAITING", "REJECTED"])
    val response: ParticipantResponse,
    @field:Schema(example = "운동 1시간", nullable = true, description = "SIGNED 면 non-null")
    val mission: String?,
    @field:Schema(example = "{\"v\":1,\"g\":1000,\"s\":[[10,20,30,40]]}", nullable = true, description = "SIGNED 면 non-null")
    val signature: String?,
    @field:Schema(example = "2026-08-03 11:25:00", nullable = true, description = "KST 기준. SIGNED 면 non-null")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val signedAt: LocalDateTime?,
    @field:Schema(example = "false")
    val forfeited: Boolean,
    @field:Schema(
        example = "WIN",
        nullable = true,
        description = "서버 판정값. 판정 전 null — 진행 중 그룹의 기권자만 기권 즉시 LOSE",
    )
    val outcome: Outcome?,
    @field:Schema(nullable = true, description = "인증 행이 있는 참가자(시작된 챌린지의 서명자)만")
    val verification: PartyVerificationDto?,
    @field:Schema(
        example = "15000",
        nullable = true,
        description = "판 종료로 이 참가자 잔액에 돌아온 포인트(JSON number) = 내 BET_RELEASE + BET_TRANSFER(point-ledger L4·L5). " +
            "TEXT · 정산 전 · response != SIGNED 면 null. 정산된 판의 SIGNED 참가자는 전원 non-null(받지 않는 사람은 0). " +
            "진행 중 그룹의 기권자도 종료 전까지 null. 서버 확정값 — 앱이 분배를 계산하지 않는다",
    )
    val payout: Long?,
)

@Schema(description = "영혼의 맹세 계약서 — 본문과 완결 여부. 서명은 참가자에 있다")
data class ContractDto(
    val content: String,
    @field:Schema(description = "시작 = 계약 완결. true 인 시점에만 챌린지가 IN_PROGRESS 다")
    val isFinalized: Boolean,
)
