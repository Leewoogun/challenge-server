package com.lwg.challenge.controller.challenge.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import com.lwg.challenge.controller.common.BaseResponse
import com.lwg.challenge.domain.challenge.BetType
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import com.lwg.challenge.controller.common.WIRE_DATE
import com.lwg.challenge.controller.common.WIRE_DATETIME
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * challenge-create 의 요청/응답 DTO 모음 (api-contract §1~5, status: confirmed).
 *
 * ## 직렬화 규약 — 함부로 바꾸지 말 것
 * - `LocalDate` → `@JsonFormat(shape = STRING, pattern = "yyyy-MM-dd")` 로 **평문 ISO date** 고정.
 *   모바일이 kotlinx-datetime 을 안 쓰고 `String` 으로 받기 때문에 `[2026,7,28]` 배열이 나가면 즉시 깨진다.
 *   Jackson 설정에 의존하지 않도록 어노테이션을 명시했고, 슬라이스 테스트가 실제 JSON 문자열을 assert 한다.
 * - `LocalDateTime` → `@JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")` (ADR-0010). **`T` 도 `Z` 도 오프셋도 밀리초도 없다.**
 *   모바일은 이 패턴 전용 커스텀 파서를 쓰며 `T` 구분자가 오면 **실패한다**(실패하는 것 자체가 테스트로 고정돼 있다).
 *   즉 서버가 표기를 흘리면 조용히 통과하지 않는다.
 * - `opponent.profileImageUrl` 과 내기 3필드의 `betContent`/`betPoint`(point-bet §0.4 — 종류에 따라 한쪽이 null) 외의
 *   필드는 절대 null / 누락으로 내보내지 않는다.
 *   모바일 DTO 가 전 필드에 기본값을 두는 방어적 패턴이라 누락이 빈 카드로 조용히 삼켜진다.
 */

// ─── 1. POST /api/v1/challenges ──────────────────────────────────

@Schema(description = "챌린지 신청 요청")
data class CreateChallengeBody(
    // 개수·중복·본인 포함은 service 가 순서대로 검사한다(계약 §1 에러 표) — 빈 배열·null 도 거기서 같은 문구로 거부된다.
    @field:Schema(
        example = "[42, 43]",
        description = "초대할 친구 user id 1~4개(본인 포함 5명). 순서 = 초대 순(계약서·상세 참가자 순서). " +
            "전원 신청자와 ACCEPTED 친구여야 한다. group-challenge 에서 단일 opponentId 를 대체했다",
    )
    val opponentIds: List<Long?>?,

    // trim 후 1자 이상은 service 가 검증한다 (공백만 입력한 경우 @Size 로는 못 잡는다).
    @field:Size(max = 100, message = "미션은 1자 이상 100자 이하로 입력해주세요")
    @field:Schema(example = "오늘 운동 1시간 하기", description = "챌린저 본인의 미션. trim 후 1~100자")
    val myMission: String?,

    /**
     * 내기 3필드(point-bet 계약 §2). 🔴 세 필드 모두 **키 누락과 명시적 null 이 같다** — 앱은 `encodeDefaults=true` 라
     * 안 쓰는 쪽을 `null` 로 키째 보낸다. 검증(종류 → 조합 → 길이 → 금액)은 전부 service 가 계약의 순서대로 한다.
     *
     * 🔴 `betContent` 에 `@Size` 를 두지 않는다 — 바인딩 시점 검증은 service 의 검사 순서보다 먼저 걸려,
     * `betType` 이 없거나 조합이 틀린 요청에 길이 문구가 나간다. 길이 검사는 service 의 `MSG_BET_LENGTH`.
     */
    @field:Schema(
        example = "POINT",
        allowableValues = ["TEXT", "POINT"],
        description = "내기 종류(필수). 없거나 두 값 밖이면 700 '내기 종류를 선택해주세요'",
    )
    val betType: String?,

    @field:Schema(
        example = "커피 사기",
        nullable = true,
        description = "TEXT 면 필수(trim 후 1~100자). POINT 면 null 이어야 한다 — 빈 문자열 \"\" 도 조합 불일치(700)",
    )
    val betContent: String?,

    @field:Schema(
        example = "10000",
        nullable = true,
        description = "POINT 면 필수, 1 이상 정수(1인당 건 포인트). TEXT 면 null 이어야 한다. " +
            "잔액 < betPoint 면 700 '포인트가 부족해요'. 정수 JSON number(Long 범위)만 — 1.5·10000.0·\"10000\"·true·범위 밖은 " +
            "본문 형식 검사에서 700 '걸 포인트는 정수로 입력해주세요'(P19, 다른 모든 검사보다 먼저)",
    )
    // 🔴 P19 — 필드 전용 엄격 deserializer. 전역 Jackson 설정은 건드리지 않는다. 이유는 [StrictBetPointDeserializer].
    @JsonDeserialize(using = StrictBetPointDeserializer::class)
    val betPoint: Long?,

    /**
     * 마감 날짜 — KST `yyyy-MM-dd` **문자열** (challenge-deadline-date 계약 §1). 그 날짜가 끝나는 순간이 마감이다.
     *
     * ## 🔴 `LocalDate` 가 아니라 `String` 인 이유
     *
     * `@JsonFormat(pattern = WIRE_DATE)` 로 `LocalDate` 를 받으면 Jackson 이 `ofPattern` 포매터
     * (ResolverStyle **SMART**)로 파싱해 `2026-02-30` 을 **조용히 `2026-02-28` 로 바꾼다** — 사용자가
     * 고르지 않은 날짜로 챌린지가 걸린다. 그래서 문자열로 받고 service 가 STRICT 로 파싱한다.
     * 형식 오류·없는 날짜·범위 밖이 같은 700 문구로 나가는 것도 이 경로라서다(계약 백엔드측 주의사항 ①).
     */
    @field:NotNull(message = "마감을 선택해주세요")
    @field:Schema(
        example = "2026-11-20",
        description = "마감 날짜 (KST, yyyy-MM-dd). 서버 오늘 ~ 오늘+3개월(달력 기준, 양끝 포함). 마감 = 이 날짜 익일 00:00",
    )
    val challengeDate: String?,

    /**
     * 영혼의 맹세 서명 — 벡터 스트로크 JSON **문자열** (soul-oath).
     *
     * ## 🔴 `JsonNode`(JSON 객체)가 아니라 `String` 인 이유
     *
     * 계약 §4.4의 검증 순서가 **"길이 → 파싱"** 이다. `JsonNode` 로 받으면 **DTO 바인딩 시점에
     * Jackson 이 이미 전체를 파싱**해서, 검증기가 길이를 먼저 보든 말든 파싱 비용은 이미 치러진 뒤다.
     * 즉 상한 검사가 악의적 대용량을 막지 못한다. **문자열로 받아야 그 순서가 실제로 성립한다.**
     *
     * 부수 효과로 **모바일이 인코딩한 바이트가 그대로 저장된다** — `JsonNode.toString()` 은
     * 재직렬화라 구조는 같아도 바이트가 같다는 보장이 없다(§4.2 "무손실").
     */
    @field:NotNull(message = "서명을 해주세요")
    @field:Schema(example = "{\"v\":1,\"g\":1000,\"s\":[[123,456,130,460]]}", description = "서명 벡터 스트로크 JSON 문자열")
    val signature: String?,

    // 🔴 `rejectRule` 은 G29 로 삭제됐다 — 거절은 항상 "남은 사람끼리" 다. 옛 앱이 보내도 알 수 없는 키라 무시된다
    //    (Spring Boot 기본 FAIL_ON_UNKNOWN_PROPERTIES=false, 테스트로 고정).
)

@Schema(description = "챌린지 신청 응답")
data class ChallengeCreateResponse(
    val data: ChallengeCreateData,
) : BaseResponse()

@Schema(description = "생성된 챌린지 요약")
data class ChallengeCreateData(
    @field:Schema(example = "7")
    val challengeId: Long,
    @field:Schema(example = "PENDING", description = "생성 직후는 항상 PENDING")
    val status: ChallengeStatus,
    @field:Schema(example = "2026-07-28", description = "KST 기준 날짜. 평문 ISO date 문자열")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATE)
    val challengeDate: LocalDate,
    @field:Schema(example = "2026-08-01 00:00:00", description = "KST 기준. challengeDate 익일 00:00")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val deadline: LocalDateTime,
)

// ─── 2. GET /api/v1/challenges/received ──────────────────────────

@Schema(description = "받은 도전장 목록 응답")
data class ReceivedChallengesResponse(
    val data: ReceivedChallengesData,
) : BaseResponse()

@Schema(description = "받은 도전장 리스트. 없으면 빈 배열")
data class ReceivedChallengesData(
    val challenges: List<ReceivedChallengeItem>,
)

@Schema(description = "받은 도전장 1건 (PENDING + 마감 미경과)")
data class ReceivedChallengeItem(
    @field:Schema(example = "7")
    val challengeId: Long,
    @field:Schema(example = "TEXT", description = BetSchemaDoc.TYPE)
    val betType: BetType,
    @field:Schema(example = "커피 사기", nullable = true, description = BetSchemaDoc.CONTENT)
    val betContent: String?,
    @field:Schema(nullable = true, description = BetSchemaDoc.POINT)
    val betPoint: Long?,
    @field:Schema(example = "2026-07-28")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATE)
    val challengeDate: LocalDate,
    @field:Schema(example = "2026-08-01 00:00:00", description = "KST 기준")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val deadline: LocalDateTime,
    @field:Schema(example = "2026-07-28 11:11:00", description = "KST 기준. 초 단위로 절삭")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val createdAt: LocalDateTime,
    @field:Schema(description = "도전장을 보낸 사람(신청자) — 이름은 1:1 때 그대로다")
    val opponent: ReceivedChallengeOpponentDto,
    @field:Schema(example = "3", description = "나 포함, 거절자 제외 인원. 1:1 = 2")
    val participantCount: Int,
    @field:Schema(description = "신청자·나·거절자를 뺀 다른 초대자. 1:1 = []")
    val members: List<MemberDto>,
)

@Schema(description = "다른 참가자 한 명과 그 응답")
data class MemberDto(
    @field:Schema(example = "43")
    val userId: Long,
    @field:Schema(example = "지연")
    val nickname: String,
    @field:Schema(nullable = true)
    val profileImageUrl: String?,
    @field:Schema(example = "false", description = "신청자인가 — 시작 대기 목록에서 내가 초대받은 쪽이면 맨 앞이 신청자다")
    val isChallenger: Boolean,
    @field:Schema(example = "SIGNED", allowableValues = ["SIGNED", "WAITING", "REJECTED"])
    val response: ParticipantResponse,
)

// ─── 2-1. GET /api/v1/challenges/waiting (group-challenge 계약 §8) ──

@Schema(description = "시작 대기 목록 응답")
data class WaitingChallengesResponse(
    val data: WaitingChallengesData,
) : BaseResponse()

@Schema(description = "내가 서명한 PENDING(마감 전), id 내림차순. 1:1 보낸 도전장 포함. 없으면 빈 배열")
data class WaitingChallengesData(
    val challenges: List<WaitingChallengeItem>,
)

@Schema(description = "시작 대기 1건")
data class WaitingChallengeItem(
    @field:Schema(example = "24")
    val challengeId: Long,
    @field:Schema(example = "true", description = "내가 신청자인가")
    val sentByMe: Boolean,
    @field:Schema(example = "true", description = "서버 판정 — 상세의 canStartNow 와 같은 값. 앱이 조건을 다시 세우지 않는다")
    val canStartNow: Boolean,
    @field:Schema(example = "운동 1시간")
    val myMission: String,
    @field:Schema(example = "TEXT", description = BetSchemaDoc.TYPE)
    val betType: BetType,
    @field:Schema(example = "치킨 사기", nullable = true, description = BetSchemaDoc.CONTENT)
    val betContent: String?,
    @field:Schema(nullable = true, description = BetSchemaDoc.POINT)
    val betPoint: Long?,
    @field:Schema(example = "2026-11-21 00:00:00", description = "KST 기준")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val deadline: LocalDateTime,
    @field:Schema(description = "나를 뺀 전원(거절자 포함), 신청자 → 초대 순")
    val members: List<MemberDto>,
)

/**
 * 도전장을 보낸 사람. 받은 도전장은 내가 OPPONENT 참가자인 것만 조회되므로 DB 상 challenger 가
 * 항상 **내 시점의 상대**다 — 홈 진행 중 목록의 `opponent` 와 같은 이름으로 맞춘다.
 *
 * [mission] 은 DB 상 CHALLENGER 참가자 행의 `mission` 이지만 "상대가 스스로에게 건 미션" 이라
 * 화면에서 상대 정보와 한 덩어리로 읽혀 이 안에 둔다.
 */
@Schema(description = "도전장을 보낸 상대")
data class ReceivedChallengeOpponentDto(
    @field:Schema(example = "42")
    val id: Long,
    @field:Schema(example = "민수")
    val nickname: String,
    /** **nullable** — 카카오 프로필 미설정 가능. 본 응답에서 유일하게 null 이 될 수 있는 필드. */
    @field:Schema(example = "https://cdn/u/42.jpg", nullable = true)
    val profileImageUrl: String?,
    @field:Schema(example = "오늘 운동 1시간 하기")
    val mission: String,
)

// ─── 3. POST /api/v1/challenges/{id}/accept ──────────────────────

@Schema(description = "챌린지 수락 요청")
data class AcceptChallengeBody(
    @field:Size(max = 100, message = "미션은 1자 이상 100자 이하로 입력해주세요")
    @field:Schema(example = "책 30페이지 읽기", description = "수락자 본인의 미션. 내 참가자 행의 mission 에 저장된다")
    val myMission: String?,

    /**
     * 영혼의 맹세 서명 JSON **문자열**. 이 요청 하나로 수락 + 서명 + IN_PROGRESS 전환이
     * **원자적으로** 일어난다. 타입이 `String` 인 이유는 [CreateChallengeBody.signature] 참조.
     */
    @field:NotNull(message = "서명을 해주세요")
    @field:Schema(example = "{\"v\":1,\"g\":1000,\"s\":[[10,20,30,40]]}", description = "서명 벡터 스트로크 JSON 문자열")
    val signature: String?,
)

@Schema(description = "챌린지 수락 응답")
data class AcceptChallengeResponse(
    val data: ChallengeStatusData,
) : BaseResponse()

// ─── 4. POST /api/v1/challenges/{id}/reject ──────────────────────

@Schema(description = "챌린지 거절 응답")
data class RejectChallengeResponse(
    val data: ChallengeStatusData,
) : BaseResponse()

/** accept(`IN_PROGRESS`) / reject(`REJECTED`) 공통 응답 데이터. */
@Schema(description = "전이된 챌린지 상태")
data class ChallengeStatusData(
    @field:Schema(example = "7")
    val challengeId: Long,
    @field:Schema(example = "IN_PROGRESS")
    val status: ChallengeStatus,
)

// ─── 4-1. POST /api/v1/challenges/{id}/start (group-challenge 계약 §5) ──

@Schema(description = "지금 시작 응답 — status 는 항상 IN_PROGRESS")
data class StartChallengeResponse(
    val data: ChallengeStatusData,
) : BaseResponse()

// ─── 5. DELETE /api/v1/challenges/{id} ───────────────────────────

/**
 * 취소 응답. 삭제된 row 의 id 를 돌려준다 — 모바일이 어떤 카드를 지울지 대조하는 데 쓴다.
 *
 * friends 의 `CancelFriendRequestResponse(data.requestId)` 와 같은 모양 (프로젝트 일관성).
 * 204 No Content 는 쓰지 않는다 (프로젝트 규약).
 */
@Schema(description = "챌린지 취소 응답")
data class CancelChallengeResponse(
    val data: CancelChallengeData,
) : BaseResponse()

@Schema(description = "취소된 챌린지 id")
data class CancelChallengeData(
    @field:Schema(example = "7")
    val challengeId: Long,
)

// ─── 6. POST /api/v1/challenges/{id}/forfeit ─────────────────────

/**
 * 기권 응답 (challenge-forfeit 계약 §1).
 *
 * 🔴 **요청 본문이 없다.** 기권자는 JWT 의 주체다 — `userId` 를 body 나 쿼리로 받으면
 * **남의 챌린지를 기권시킬 수 있는 문**이 열린다. 그래서 이 파일에 `ForfeitChallengeBody` 가
 * 없는 것이 의도다. 만들지 마라.
 */
@Schema(description = "기권 응답 — 기권자의 패배가 즉시 확정된다(남은 사람이 1명이면 챌린지도 끝난다)")
data class ForfeitChallengeResponse(
    val data: ForfeitChallengeData,
) : BaseResponse()

@Schema(description = "기권으로 확정된 결과")
data class ForfeitChallengeData(
    @field:Schema(example = "7")
    val challengeId: Long,

    /** `COMPLETED`(남은 사람 1명 — 1:1 은 항상) 또는 `IN_PROGRESS`(남은 2명 이상이 계속, G4). */
    @field:Schema(
        example = "COMPLETED",
        allowableValues = ["COMPLETED", "IN_PROGRESS"],
        description = "COMPLETED = 남은 사람 1명이라 끝났다(1:1 은 항상). IN_PROGRESS = 남은 2명 이상이 계속한다",
    )
    val status: ChallengeStatus,

    // 🔴 역할 기준 `result`(CHALLENGER_WIN 등)는 삭제됐다 — N명에서 정의되지 않는다 (group-challenge 계약 §7).

    /**
     * **요청자(= 기권자) 시점.** 항상 `LOSE` 다.
     *
     * 🔴 상수처럼 보이지만 서버가 박아 넣는 값이 아니라 판정 함수(`ChallengeVerdict.decideAll`)를 실제로
     * 태운 결과다.
     */
    @field:Schema(example = "LOSE", description = "요청자 시점. 기권자가 부르는 API 라 항상 LOSE")
    val myResult: Outcome,

    /** 확정 시각. `COMPLETED` 일 때만 — 1:1 에서는 기권 시각이기도 하다(V12). */
    @field:Schema(example = "2026-09-05 14:23:11", nullable = true, description = "KST 기준. COMPLETED 일 때만 non-null")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = WIRE_DATETIME)
    val completedAt: LocalDateTime?,
)

// ─── 7. GET /api/v1/challenges/bet-eligibility (notification-landing N7 §1) ──

@Schema(description = "걸 수 있는지 응답 — 초대하려는 친구마다 canBet 불리언만. 잔액 숫자는 어디에도 없다")
data class BetEligibilityResponse(
    val data: BetEligibilityData,
) : BaseResponse()

@Schema(description = "판정 결과")
data class BetEligibilityData(
    @field:Schema(
        example = "10000",
        description = "판정에 쓴 금액 — 요청 그대로. 앱이 늦게 온 응답을 현재 금액과 대조해 버리는 데 쓴다",
    )
    val betPoint: Long,

    @field:Schema(description = "요청의 userIds 순서 그대로, 같은 개수")
    val items: List<BetEligibilityItem>,

    @field:Schema(
        description = "point-ledger L14 — 요청 userIds 안에서 서로 친구가 아닌 쌍(신청자 제외), 초대 순(userIdA 가 먼저 초대된 쪽). " +
            "userIds 가 2명 이상일 때만 계산, 없으면 []. TEXT 판에도 같은 값이 나가지만 막는 것은 POINT 생성뿐이다",
    )
    val nonFriendPairs: List<NonFriendPair>,
)

@Schema(description = "서로 친구가 아닌 초대자 한 쌍 (point-ledger §7) — 원소는 배열이 아니라 객체, 두 키 모두 non-null")
data class NonFriendPair(
    @field:Schema(example = "43", description = "먼저 초대된 쪽")
    val userIdA: Long,
    @field:Schema(example = "44")
    val userIdB: Long,
)

@Schema(description = "초대자 한 명의 판정")
data class BetEligibilityItem(
    @field:Schema(example = "12")
    val userId: Long,

    @field:Schema(
        example = "true",
        description = "그 사용자의 현재 잔액 ≥ betPoint 이면 true(같으면 걸 수 있다). 조회 시점의 값이다 — " +
            "생성 요청에서 서버가 같은 검사를 다시 한다",
    )
    val canBet: Boolean,
)
