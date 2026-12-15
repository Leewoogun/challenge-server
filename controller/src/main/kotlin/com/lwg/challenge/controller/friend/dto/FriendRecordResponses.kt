package com.lwg.challenge.controller.friend.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.lwg.challenge.controller.common.BaseResponse
import com.lwg.challenge.controller.common.WIRE_DATE
import com.lwg.challenge.controller.challenge.dto.BetSchemaDoc
import com.lwg.challenge.controller.common.WIRE_DATETIME
import com.lwg.challenge.domain.challenge.BetType
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.ParticipantResponse
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.LocalDateTime

/** GET /api/v1/friends/{friendId}/record 응답 — friend-record api-contract §1. */
@Schema(description = "친구와의 전적 — 스코어 + 진행 중 (BaseResponse 상속)")
data class FriendRecordResponse(
    val data: FriendRecordData,
) : BaseResponse()

@Schema(description = "친구 프로필 + 스코어 4값 + 진행 중 챌린지")
data class FriendRecordData(
    val friend: FriendProfileDto,
    val score: FriendScoreDto,
    @field:Schema(description = "PENDING(마감 미경과) + IN_PROGRESS, deadline 오름차순. 빈 배열 가능")
    val ongoing: List<FriendOngoingDto>,
)

data class FriendProfileDto(
    @field:Schema(example = "42")
    val userId: Long,
    @field:Schema(example = "수아")
    val nickname: String,
    @field:Schema(nullable = true, description = "프로필 없으면 null")
    val profileImageUrl: String?,
)

/**
 * 스코어 4값 — **서버 확정**. 앱은 이 값들로 다른 값(내 패·합계·승률)을 파생하지 않는다.
 *
 * 🔴 불변식 `myWins + friendWins + draws + bothLose == §2 목록 전체 건수` (`FriendRecordServiceTest` 고정).
 * `BOTH_LOSE` 는 내 패이지만 친구 승이 아니라 [friendWins] 에 들어가지 않는다 (spec D3).
 */
@Schema(description = "스코어 4값 — 큰 숫자 myWins : friendWins, 보조 줄 draws · bothLose")
data class FriendScoreDto(
    @field:Schema(example = "2", description = "내 관점 WIN 건수")
    val myWins: Int,
    @field:Schema(example = "1", description = "친구 관점 WIN 건수")
    val friendWins: Int,
    @field:Schema(example = "1")
    val draws: Int,
    @field:Schema(example = "1")
    val bothLose: Int,
)

@Schema(description = "진행 중 카드")
data class FriendOngoingDto(
    @field:Schema(example = "31")
    val challengeId: Long,
    /** 닫힌 2값 — 쿼리가 `PENDING`·`IN_PROGRESS` 만 싣는다 (계약 §1). */
    @field:Schema(example = "IN_PROGRESS", allowableValues = ["PENDING", "IN_PROGRESS"])
    val status: ChallengeStatus,
    /**
     * 내가 신청자(challenger)인가. 🔴 non-null, 항상 실린다 — 앱 탭 목적지가 이 값으로 갈린다
     * (`PENDING && !sentByMe` → 수락 화면). 미션 null 로 방향을 역산하지 않게 하는 필드다.
     */
    @field:Schema(example = "true", description = "내가 신청자인가. PENDING 에서 보낸/받은 도전장을 가른다")
    val sentByMe: Boolean,
    @field:Schema(
        example = "WAITING",
        allowableValues = ["SIGNED", "WAITING"],
        description = "내 응답 (G27). 탭 목적지: WAITING 이면 맹세 화면, 그 외는 상세. 그룹에선 sentByMe=false 여도 이미 서명했을 수 있다",
    )
    val myResponse: ParticipantResponse,
    @field:Schema(example = "2026-11-21 00:00:00", description = "KST 기준 yyyy-MM-dd HH:mm:ss")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val deadline: LocalDateTime,
    @field:Schema(nullable = true, description = "PENDING 이고 내가 받은 쪽이면 null (수락 때 쓴다)")
    val myMission: String?,
    @field:Schema(nullable = true, description = "PENDING 이고 내가 보낸 쪽이면 null")
    val friendMission: String?,
    @field:Schema(example = "TEXT", description = BetSchemaDoc.TYPE)
    val betType: BetType,
    @field:Schema(example = "커피 사기", nullable = true, description = BetSchemaDoc.CONTENT)
    val betContent: String?,
    @field:Schema(nullable = true, description = BetSchemaDoc.POINT)
    val betPoint: Long?,
    @field:Schema(example = "2", description = "나 포함, 거절자 제외 인원. 1:1 = 2 (group-challenge)")
    val participantCount: Int,
)

/** GET /api/v1/friends/{friendId}/challenges 응답 — friend-record api-contract §2. */
@Schema(description = "친구와의 지난 챌린지 커서 목록 (BaseResponse 상속)")
data class FriendChallengesResponse(
    val data: FriendChallengesData,
) : BaseResponse()

/**
 * 🔴 불변식 `isPageEnd == (nextChallengeId == null)` — 서비스의 `FriendChallengePage` 에서 한 출처로 만든다.
 */
@Schema(description = "지난 챌린지(COMPLETED) 한 페이지 + 페이지 끝 신호")
data class FriendChallengesData(
    @field:Schema(description = "COMPLETED 만, id 내림차순. 빈 배열 가능")
    val challenges: List<FriendChallengeDto>,
    @field:Schema(
        example = "12",
        nullable = true,
        description = "다음 페이지 첫 항목의 id. 다음 요청의 nextChallengeId 에 그대로 실을 값(포함 경계). " +
            "isPageEnd=true 이면 null.",
    )
    val nextChallengeId: Long?,
    @field:Schema(example = "false", description = "더 가져올 페이지가 없으면 true. true 이면 nextChallengeId 는 null.")
    val isPageEnd: Boolean,
)

/** 보관함 카드에서 `opponentNickname` 을 뺀 6필드 — 상대가 고정된 화면이다 (계약 §2 카드 DTO 결정). */
@Schema(description = "지난 챌린지 카드 1건")
data class FriendChallengeDto(
    @field:Schema(example = "19")
    val challengeId: Long,
    /** 표시용 마감일. 🔴 정렬 키가 아니다 — 목록은 id 내림차순이다. */
    @field:Schema(example = "2026-11-02", description = "KST 기준 날짜 (표시용, 정렬 키 아님)")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATE)
    val challengeDate: LocalDate,
    @field:Schema(example = "운동 1시간")
    val myMission: String,
    @field:Schema(example = "책 30페이지")
    val friendMission: String,
    @field:Schema(example = "TEXT", description = BetSchemaDoc.TYPE)
    val betType: BetType,
    @field:Schema(example = "커피 사기", nullable = true, description = BetSchemaDoc.CONTENT)
    val betContent: String?,
    @field:Schema(nullable = true, description = BetSchemaDoc.POINT)
    val betPoint: Long?,
    /** `WIN` / `LOSE` / `DRAW` / `BOTH_LOSE` — `BOTH_LOSE` 는 `LOSE` 로 접히지 않는다. */
    @field:Schema(example = "WIN", description = "그 친구와의 **쌍 결과**(G6) — 그룹 판이면 내 그룹 결과와 다를 수 있다")
    val myResult: Outcome,
    @field:Schema(example = "2", description = "그 판의 서명한 당사자 수. 3 이상이면 카드에 '{n}명 챌린지' 라벨 (group-challenge)")
    val participantCount: Int,
    @field:Schema(example = "10000", nullable = true, description = "이 판에서 내 장부 변화 합 = 내 BET_TRANSFER 합(JSON number, point-ledger §7-1). +면 받을 돈이 생김. " +
            "null ⟺ TEXT 또는 아직 종료 전. 종료된 포인트 판은 0 포함 non-null. 서버 확정값")
    val myNetTransfer: Long?,
)
