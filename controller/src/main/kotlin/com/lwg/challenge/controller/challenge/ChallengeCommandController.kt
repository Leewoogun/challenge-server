package com.lwg.challenge.controller.challenge

import com.lwg.challenge.controller.challenge.dto.wirePoint
import com.lwg.challenge.controller.challenge.dto.wireContent
import com.lwg.challenge.controller.challenge.dto.AcceptChallengeBody
import com.lwg.challenge.controller.challenge.dto.AcceptChallengeResponse
import com.lwg.challenge.controller.challenge.dto.BetEligibilityData
import com.lwg.challenge.controller.challenge.dto.BetEligibilityItem
import com.lwg.challenge.controller.challenge.dto.BetEligibilityResponse
import com.lwg.challenge.controller.challenge.dto.NonFriendPair
import com.lwg.challenge.controller.challenge.dto.CancelChallengeData
import com.lwg.challenge.controller.challenge.dto.ChallengeDetailData
import com.lwg.challenge.controller.challenge.dto.ChallengeDetailResponse
import com.lwg.challenge.controller.challenge.dto.ContractDto
import com.lwg.challenge.controller.challenge.dto.TransferDto
import com.lwg.challenge.controller.challenge.dto.TransferUserDto
import com.lwg.challenge.controller.challenge.dto.MemberDto
import com.lwg.challenge.controller.challenge.dto.ParticipantDto
import com.lwg.challenge.controller.challenge.dto.PartyVerificationDto
import com.lwg.challenge.controller.challenge.dto.StartChallengeResponse
import com.lwg.challenge.controller.challenge.dto.WaitingChallengeItem
import com.lwg.challenge.controller.challenge.dto.WaitingChallengesData
import com.lwg.challenge.controller.challenge.dto.WaitingChallengesResponse
import com.lwg.challenge.controller.challenge.dto.CancelChallengeResponse
import com.lwg.challenge.controller.challenge.dto.ChallengeCreateData
import com.lwg.challenge.controller.challenge.dto.ChallengeCreateResponse
import com.lwg.challenge.controller.challenge.dto.ChallengeStatusData
import com.lwg.challenge.controller.challenge.dto.CreateChallengeBody
import com.lwg.challenge.controller.challenge.dto.ForfeitChallengeData
import com.lwg.challenge.controller.challenge.dto.ForfeitChallengeResponse
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengeItem
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengeOpponentDto
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengesData
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengesResponse
import com.lwg.challenge.controller.challenge.dto.RejectChallengeResponse
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.domain.common.exception.UnauthorizedException
import com.lwg.challenge.service.challenge.ChallengeCommandService
import com.lwg.challenge.service.challenge.ChallengeDetailService
import com.lwg.challenge.service.challenge.ChallengeForfeitService
import com.lwg.challenge.service.challenge.ForfeitView
import com.lwg.challenge.service.challenge.ChallengeDetailView
import com.lwg.challenge.service.challenge.MemberView
import com.lwg.challenge.service.challenge.ReceivedChallengeView
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.temporal.ChronoUnit

/**
 * 챌린지 신청 / 수락 / 거절 / 취소 컨트롤러 (challenge-create api-contract §1~5).
 *
 * 조회 전용 `GET /challenges/active` 는 [ActiveChallengeController] (home-feed) 가 계속 담당한다.
 * 같은 `/api/v1/challenges` 네임스페이스를 공유하지만 기존 응답 shape 은 건드리지 않는다.
 *
 * 인증은 SecurityFilterChain `.anyRequest().authenticated()` + `JwtAuthenticationFilter` 담당.
 * 정상 케이스 principal 은 userId(Long).
 *
 * **시간 직렬화 (ADR-0010)**: DB 의 `LocalDateTime` 이 이미 KST 라 **변환 없이 그대로** 내보낸다.
 * `createdAt` 만 나노초가 붙으므로 **초 단위로 절삭**한다 — 계약이 밀리초·나노초를 금지한다.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Challenge", description = "챌린지 신청 / 수락 / 거절 / 지금 시작 / 취소")
class ChallengeCommandController(
    private val challengeCommandService: ChallengeCommandService,
    private val challengeDetailService: ChallengeDetailService,
    private val challengeForfeitService: ChallengeForfeitService,
) {

    @GetMapping("/challenges/{id}")
    @Operation(
        summary = "챌린지 상세 (계약서 + 참가자별 서명·인증·결과)",
        description = "참가자(거절자 포함)만 조회 가능. participants 는 나 → 신청자 → 초대 순이다. " +
            "outcome·canStartNow 는 서버 판정값이다. 인증 현황도 participants[].verification 에 실린다(별도 API 삭제).",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun getDetail(
        @PathVariable("id") id: Long,
    ): ChallengeDetailResponse {
        val me = currentUserId()
        val view: ChallengeDetailView = challengeDetailService.getDetail(me, id)
        return ChallengeDetailResponse(
            data = ChallengeDetailData(
                challengeId = view.challengeId,
                status = view.status,
                challengeDate = view.challengeDate,
                deadline = view.deadline,
                betType = view.bet.type,
                betContent = view.bet.wireContent,
                betPoint = view.bet.wirePoint,
                // 판돈은 서버 확정값(계약 §0.3) — 서비스가 TEXT 면 null 로 넘긴다.
                pot = view.pot,
                ruleSentence = view.ruleSentence,
                settlementSentence = view.settlementSentence,
                canStartNow = view.canStartNow,
                // 순서(나 → 신청자 → 초대 순)는 서비스가 이미 정했다.
                participants = view.participants.map { p ->
                    ParticipantDto(
                        userId = p.userId,
                        nickname = p.nickname,
                        profileImageUrl = p.profileImageUrl,
                        isMe = p.isMe,
                        isChallenger = p.isChallenger,
                        response = p.response,
                        mission = p.mission,
                        signature = p.signature,
                        signedAt = p.signedAt?.truncatedTo(ChronoUnit.SECONDS),
                        forfeited = p.forfeited,
                        outcome = p.outcome,
                        verification = p.verification?.let {
                            PartyVerificationDto(
                                status = it.status,
                                photoUrl = it.photoUrl,
                                verifiedAt = it.verifiedAt,
                                photoDeleted = it.photoDeleted,
                                aiReason = it.aiReason,
                            )
                        },
                        // null 의미(TEXT · 정산 전 · 미서명)는 서비스가 확정했다(§0.4) — 분기 없이 옮긴다.
                        payout = p.payout,
                    )
                },
                contract = view.contract?.let { ContractDto(content = it.content, isFinalized = it.isFinalized) },
                myTransfers = view.myTransfers.map {
                    TransferDto(
                        user = TransferUserDto(userId = it.userId, nickname = it.nickname, profileImageUrl = it.profileImageUrl),
                        amount = it.amount,
                    )
                },
            ),
        )
    }

    @PostMapping("/challenges")
    @Operation(
        summary = "챌린지 신청 (PENDING 생성)",
        description = "친구 1~4명에게 챌린지를 건다(본인 포함 최대 5명). 마감 날짜(challengeDate)는 KST 오늘 ~ 오늘+3개월. " +
            "본인 불가 / 전원 ACCEPTED 친구 / 중복 id 불가. 중복 챌린지 제한은 없다(G12). " +
            "초대받은 사람의 미션은 null 로 생성되고 각자 수락하며 채운다. 거절 규칙은 고정이다(G29 — 항상 남은 사람끼리). " +
            "내기는 betType(TEXT|POINT) + betContent/betPoint 중 하나(키 누락 = null). " +
            "POINT 면 같은 트랜잭션에서 신청자 잔액을 betPoint 만큼 차감한다 — 잔액 부족은 700 '포인트가 부족해요'(챌린지 미생성, 잔액 불변). " +
            "POINT + 3명 이상이면 초대자끼리도 서로 친구여야 한다(point-ledger L14) — 아니면 700 '{A}·{B}님은 서로 친구가 아니어서 포인트 내기를 함께할 수 없어요'(초대 순 첫 쌍).",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun create(
        @Valid @RequestBody body: CreateChallengeBody,
    ): ChallengeCreateResponse {
        val me = currentUserId()
        val created: Challenge = challengeCommandService.create(
            me = me,
            // 빈 목록 검사는 service 가 한다(계약 §1 의 검사 순서). null·0 이하 원소는 존재하지 않는 상대와 같은 문구다 —
            // 단일 opponentId 시절 `@Positive` 가 하던 입력 검증이다.
            opponentIds = body.opponentIds.orEmpty().map { id ->
                id?.takeIf { it > 0 } ?: throw SnackbarException(MSG_OPPONENT_REQUIRED)
            },
            myMission = body.myMission.orEmpty(),
            // 🔴 원문 그대로 넘긴다(.orEmpty() 금지) — 키 누락·명시적 null 과 빈 문자열을 service 가 구분한다
            // (POINT 에 "" 는 조합 불일치 700, 계약 §2).
            betType = body.betType,
            betContent = body.betContent,
            betPoint = body.betPoint,
            challengeDate = body.challengeDate ?: throw SnackbarException(MSG_DEADLINE_REQUIRED),
            signature = body.signature ?: throw SnackbarException(MSG_SIGNATURE_REQUIRED),
        )
        return ChallengeCreateResponse(
            data = ChallengeCreateData(
                challengeId = created.id ?: error("저장된 challenge 의 id 가 null 일 수 없습니다"),
                status = created.status,
                challengeDate = created.challengeDate,
                deadline = created.deadline,
            ),
        )
    }

    @GetMapping("/challenges/bet-eligibility")
    @Operation(
        summary = "걸 수 있는지 — 초대하려는 친구마다 포인트 판정 (notification-landing N7)",
        description = "친구마다 canBet = 그 사람의 현재 잔액 ≥ betPoint(같으면 true). **잔액 숫자는 내리지 않는다** — 불리언뿐이다. " +
            "items 는 요청 userIds 순서 그대로다. canBet 은 조회 시점 값이고 생성(POST /challenges)이 같은 검사를 다시 한다. " +
            "userIds 는 `userIds=12,15` 와 `userIds=12&userIds=15` 둘 다 받는다. " +
            "에러는 전부 700 이고 생성과 같은 검사·문구·순서다: betPoint 없음·정수 아님·1 미만 → userIds 없음·빈 값·숫자 아님 → " +
            "5명 이상 → 중복 → 자기 자신 → 없는·비활성 사용자 → 친구 아님. 친구가 아니거나 없는 사용자가 있으면 canBet 을 하나도 내리지 않는다. " +
            "nonFriendPairs(point-ledger L14) = userIds 안에서 서로 친구가 아닌 쌍(초대 순, 2명 이상일 때만, 없으면 []).",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun betEligibility(
        // 🔴 문자열로 받아 직접 파싱한다 — Long 으로 받으면 "abc"·"1.5" 가 타입 변환 예외(500/400)가 된다.
        //    파싱 실패는 null 로 넘기고, 검사·문구·순서는 service 가 생성과 같은 함수로 정한다(계약 §1).
        @RequestParam("betPoint", required = false) betPoint: String?,
        @RequestParam("userIds", required = false) userIds: List<String>?,
    ): BetEligibilityResponse {
        val view = challengeCommandService.betEligibility(
            me = currentUserId(),
            betPoint = betPoint?.trim()?.toLongOrNull(),
            userIds = parseUserIds(userIds),
        )
        return BetEligibilityResponse(
            data = BetEligibilityData(
                betPoint = view.betPoint,
                items = view.items.map { BetEligibilityItem(userId = it.userId, canBet = it.canBet) },
                nonFriendPairs = view.nonFriendPairs.map { (a, b) -> NonFriendPair(userIdA = a, userIdB = b) },
            ),
        )
    }

    @GetMapping("/challenges/received")
    @Operation(
        summary = "받은 도전장 목록 (PENDING + 마감 미경과)",
        description = "내가 아직 응답하지 않은 초대(PENDING)를 created_at DESC 로 반환. " +
            "마감 지난 건은 DB 에서 PENDING 인 채로 두고 응답에서만 제외한다 (lazy expiry).",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun listReceived(): ReceivedChallengesResponse {
        val me = currentUserId()
        val received: List<ReceivedChallengeView> = challengeCommandService.listReceived(me)
        return ReceivedChallengesResponse(
            data = ReceivedChallengesData(challenges = received.map { it.toDto() }),
        )
    }

    @GetMapping("/challenges/waiting")
    @Operation(
        summary = "시작 대기 목록 (내가 서명한 PENDING + 마감 미경과)",
        description = "신청자 포함, 내가 서명했고 아직 시작 전인 챌린지를 id DESC 로 반환한다 — 1:1 보낸 도전장 포함(G20). " +
            "canStartNow 는 상세와 같은 서버 판정이다. 페이지네이션 없음(대상이 마감 전 PENDING 뿐).",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun listWaiting(): WaitingChallengesResponse {
        val me = currentUserId()
        val waiting = challengeCommandService.listWaiting(me)
        return WaitingChallengesResponse(
            data = WaitingChallengesData(
                challenges = waiting.map { w ->
                    WaitingChallengeItem(
                        challengeId = w.challengeId,
                        sentByMe = w.sentByMe,
                        canStartNow = w.canStartNow,
                        myMission = w.myMission,
                        betType = w.bet.type,
                        betContent = w.bet.wireContent,
                        betPoint = w.bet.wirePoint,
                        deadline = w.deadline,
                        members = w.members.map { it.toDto() },
                    )
                },
            ),
        )
    }

    @PostMapping("/challenges/{id}/start")
    @Operation(
        summary = "지금 시작 (G9) → IN_PROGRESS",
        description = "신청자만 · PENDING · 마감 전 · 서명 2명 이상(신청자 포함) · 응답 대기자가 있을 때만 가능하다 " +
            "(= 상세의 canStartNow). 응답하지 않은 사람은 거절 처리되고 남은 서명자로 시작한다. 요청 본문 없음. " +
            "🔴 되돌릴 수 없다.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun startNow(
        @PathVariable("id") id: Long,
    ): StartChallengeResponse {
        val started: Challenge = challengeCommandService.startNow(me = currentUserId(), challengeId = id)
        return StartChallengeResponse(
            data = ChallengeStatusData(
                challengeId = started.id ?: error("저장된 challenge 의 id 가 null 일 수 없습니다"),
                status = started.status,
            ),
        )
    }

    @PostMapping("/challenges/{id}/accept")
    @Operation(
        summary = "받은 도전장 수락(= 서명) + 내 미션 입력",
        description = "초대받은 사람 중 아직 응답하지 않은 사람만 + PENDING 만 + 마감 전만 가능. " +
            "내 응답이 마지막이면 그 자리에서 시작한다(status=IN_PROGRESS, 서명자 전원의 인증 PENDING 생성). " +
            "아직 대기자가 있으면 status=PENDING. 1:1 은 항상 IN_PROGRESS 다. " +
            "POINT 판이면 같은 트랜잭션에서 수락자 잔액을 betPoint 만큼 차감한다 — 잔액 부족은 705 '포인트가 부족해요'(서명 미기록, 잔액 불변).",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun accept(
        @PathVariable("id") id: Long,
        @Valid @RequestBody body: AcceptChallengeBody,
    ): AcceptChallengeResponse {
        val me = currentUserId()
        val accepted: Challenge = challengeCommandService.accept(
            me = me,
            challengeId = id,
            myMission = body.myMission.orEmpty(),
            signature = body.signature ?: throw SnackbarException(MSG_SIGNATURE_REQUIRED),
        )
        return AcceptChallengeResponse(
            data = ChallengeStatusData(
                challengeId = accepted.id ?: error("저장된 challenge 의 id 가 null 일 수 없습니다"),
                status = accepted.status,
            ),
        )
    }

    @PostMapping("/challenges/{id}/reject")
    @Operation(
        summary = "받은 도전장 거절",
        description = "초대받은 사람 중 아직 응답하지 않은 사람만 + PENDING 만 + 마감 전만 가능. row 는 보존한다. " +
            "status: REJECTED(파기 — 대기자 0명이고 남은 서명자가 2명 미만) / PENDING(나만 빠짐) / " +
            "IN_PROGRESS(내 거절이 마지막 응답이라 남은 서명자 2명 이상으로 시작, G29). 1:1 은 항상 REJECTED 다.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun reject(
        @PathVariable("id") id: Long,
    ): RejectChallengeResponse {
        val me = currentUserId()
        val rejected: Challenge = challengeCommandService.reject(me = me, challengeId = id)
        return RejectChallengeResponse(
            data = ChallengeStatusData(
                challengeId = rejected.id ?: error("저장된 challenge 의 id 가 null 일 수 없습니다"),
                status = rejected.status,
            ),
        )
    }

    @PostMapping("/challenges/{id}/forfeit")
    @Operation(
        summary = "기권 → 내 패배 즉시 확정 (남은 사람이 1명이면 그 사람 승리로 종료)",
        description = "서명한 당사자만 + IN_PROGRESS 만 + 아직 기권하지 않았고 **내가 아직 인증하지 않았을 때만** 가능. " +
            "남은 사람이 1명이면(1:1 은 항상) status=COMPLETED, 2명 이상이면 status=IN_PROGRESS 로 계속된다(G4). " +
            "요청 본문은 없다 — 기권자는 JWT 의 주체다. " +
            "성공하면 자정 배치를 기다리지 않고 그 자리에서 판정·전적 집계까지 끝난다. " +
            "🔴 상대의 인증 여부와 무관하게 상대가 이긴다 (기권은 \"상대에게 승리를 준다\" 는 선언이다). " +
            "🔴 되돌릴 수 없고 멱등도 아니다 — 두 번째 요청은 COMPLETED 라 code 705 로 거부된다.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun forfeit(
        @PathVariable("id") id: Long,
    ): ForfeitChallengeResponse {
        val me = currentUserId()
        val view: ForfeitView = challengeForfeitService.forfeit(me = me, challengeId = id)
        return ForfeitChallengeResponse(
            data = ForfeitChallengeData(
                challengeId = view.challengeId,
                status = view.status,
                myResult = view.myResult,
                // 판정 시각은 Clock 에서 나노초가 붙는다. 계약이 밀리초·나노초를 금지하므로
                // 다른 응답과 같은 자리에서 초 단위로 절삭한다.
                completedAt = view.completedAt?.truncatedTo(ChronoUnit.SECONDS),
            ),
        )
    }

    @DeleteMapping("/challenges/{id}")
    @Operation(
        summary = "챌린저가 보낸 PENDING 챌린지 취소 (물리 삭제)",
        description = "challenger 만 가능 + PENDING 만 가능. 마감 경과는 막지 않는다 (내 도전장 정리 목적).",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun cancel(
        @PathVariable("id") id: Long,
    ): CancelChallengeResponse {
        val me = currentUserId()
        challengeCommandService.cancel(me = me, challengeId = id)
        return CancelChallengeResponse(data = CancelChallengeData(challengeId = id))
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun currentUserId(): Long {
        val auth = SecurityContextHolder.getContext().authentication
            ?: throw UnauthorizedException("인증이 필요합니다")
        val principal = auth.principal
        return when (principal) {
            is Long -> principal
            is Number -> principal.toLong()
            is String -> principal.toLongOrNull()
                ?: throw UnauthorizedException("인증 정보가 올바르지 않습니다")
            else -> throw UnauthorizedException("인증 정보가 올바르지 않습니다")
        }
    }

    /**
     * `userIds=12,15`(쉼표) 와 `userIds=12&userIds=15`(반복) 를 같은 목록으로 편다 — 원소마다 쉼표로 다시 나눈다.
     * 없음·빈 토큰·숫자 아닌 토큰이 하나라도 있으면 null(→ service 가 `함께할 친구를 골라주세요` 700).
     */
    private fun parseUserIds(raw: List<String>?): List<Long>? {
        val tokens = raw.orEmpty().flatMap { it.split(',') }.map { it.trim() }
        if (tokens.isEmpty()) return null
        return tokens.map { it.toLongOrNull() ?: return null }
    }

    private fun ReceivedChallengeView.toDto(): ReceivedChallengeItem = ReceivedChallengeItem(
        challengeId = challengeId,
        betType = bet.type,
        betContent = bet.wireContent,
        betPoint = bet.wirePoint,
        challengeDate = challengeDate,
        deadline = deadline,
        // 나노초 자릿수가 섞이지 않도록 초 단위 절삭 (api-contract 확정).
        createdAt = createdAt.truncatedTo(ChronoUnit.SECONDS),
        // 받은 도전장의 `opponent` 는 1:1 때부터 "도전장을 보낸 사람" = 신청자다.
        opponent = ReceivedChallengeOpponentDto(
            id = challenger.userId,
            nickname = challenger.nickname,
            profileImageUrl = challenger.profileImageUrl,
            mission = challengerMission,
        ),
        participantCount = participantCount,
        members = members.map { it.toDto() },
    )

    private fun MemberView.toDto(): MemberDto = MemberDto(
        userId = person.userId,
        nickname = person.nickname,
        profileImageUrl = person.profileImageUrl,
        isChallenger = isChallenger,
        response = response,
    )

    companion object {
        // @NotNull 이 먼저 걸리므로 정상 경로에서는 도달하지 않지만, 방어적으로 같은 문구를 쓴다.
        private const val MSG_OPPONENT_REQUIRED = "상대를 찾을 수 없어요"
        private const val MSG_DEADLINE_REQUIRED = "마감을 선택해주세요"
        private const val MSG_SIGNATURE_REQUIRED = "서명을 해주세요"
    }
}
