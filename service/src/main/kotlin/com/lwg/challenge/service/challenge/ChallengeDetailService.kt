package com.lwg.challenge.service.challenge

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeResponses
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.challenge.ParticipantRole
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.domain.contract.ContractRepository
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.domain.user.UserRepository
import com.lwg.challenge.service.point.myTransfersOf
import com.lwg.challenge.service.verification.PartyVerificationView
import com.lwg.challenge.service.verification.VerificationService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime

/**
 * 챌린지 상세 조회 (soul-oath T-B3 → group-challenge 계약 §2). `GET /api/v1/challenges/{id}`.
 *
 * ## 참가자 목록을 **화면 순서로** 준다
 *
 * 나 → 신청자 → 초대 순([Challenge.orderedFor]). ①까지는 `me`/`opponent` 두 칸으로 뒤집어 줬는데, N명에서는
 * 칸 대신 순서가 그 역할을 한다 — 앱은 `/users/me` 를 부르거나 정렬하지 않는다.
 *
 * ## 🔴 판정값은 서버가 확정한 것만 나간다
 *
 * 참가자 `outcome` 은 판정 배치·기권이 저장한 값, `canStartNow` 는 [ChallengeResponses.canStartNow] —
 * 앱이 인증 상태로 승패를, 서명 수로 "지금 시작" 을 다시 세우지 않게 한다(계약 §0.4).
 *
 * 인증 정보도 여기 실린다 — 인증 현황 API 를 상세에 합쳤다(계약 §6).
 */
@Service
class ChallengeDetailService(
    private val challengeRepository: ChallengeRepository,
    private val contractRepository: ContractRepository,
    private val userRepository: UserRepository,
    private val verificationService: VerificationService,
    private val clock: Clock,
    /** `myTransfers` (point-ledger 계약 §6) — 내 BET_TRANSFER 원장 행. */
    private val pointRepository: PointRepository,
) {

    @Transactional(readOnly = true)
    fun getDetail(me: Long, challengeId: Long): ChallengeDetailView {
        val challenge: Challenge = challengeRepository.findById(challengeId)
            ?: throw OneButtonDialogException(MSG_NOT_FOUND)

        // 참가자만 볼 수 있다 — 계약서에는 미션·서명이 들어 있다. 거절한 사람도 참가자 행이 있어 볼 수 있다
        // (1:1 에서 거절한 상대가 상세를 열 수 있던 것과 같다).
        if (challenge.participantOf(me) == null) {
            throw SnackbarException(MSG_NOT_MINE)
        }

        val users = userRepository.findAllByIds(challenge.participants.map { it.userId })
        val verifications: Map<Long, PartyVerificationView> = verificationService.viewsOf(challengeId, users)
        val contract = contractRepository.findByChallengeId(challengeId)

        return ChallengeDetailView(
            challengeId = challengeId,
            status = challenge.status,
            challengeDate = challenge.challengeDate.toString(),
            deadline = challenge.deadline,
            bet = challenge.bet,
            pot = challenge.pot,
            // 🔴 계약서 본문과 같은 함수에서 만든 같은 문자열(G24). 계약서가 없는 옛 행이면 본문에도 문장이 없다.
            ruleSentence = contract?.let { ContractContent.ruleSentenceOf(challenge) },
            // P15 — ruleSentence 와 같은 규칙: 본문 렌더와 같은 함수, 계약서 없는 옛 행이면 null.
            settlementSentence = contract?.let { ContractContent.settlementSentenceOf(challenge) },
            canStartNow = ChallengeResponses.canStartNow(challenge, me, LocalDateTime.now(clock)),
            participants = challenge.orderedFor(me).map { p ->
                ParticipantView(
                    userId = p.userId,
                    nickname = users[p.userId]?.nickname ?: UNKNOWN,
                    profileImageUrl = users[p.userId]?.profileImageUrl,
                    isMe = p.userId == me,
                    isChallenger = p.role == ParticipantRole.CHALLENGER,
                    response = p.response,
                    mission = p.mission,
                    signature = p.signatureData,
                    signedAt = p.signedAt,
                    forfeited = p.forfeited,
                    outcome = p.outcome,
                    // 계약 §0.4 — 미서명자는 정산 대상이 아니므로 null. 모델상 미서명자 payout 은 이미 null 이지만 계약을 여기서 고정한다.
                    payout = p.payout.takeIf { p.response == ParticipantResponse.SIGNED },
                    verification = verifications[p.userId],
                )
            },
            contract = contract?.let { ContractView(content = it.content, isFinalized = it.isFinalized) },
            // point-ledger §6 — 종료된 포인트 판만, 문서 순서. 그 외·TEXT 는 빈 배열(null 아님).
            myTransfers = pointRepository.myTransfersOf(me, challenge).map { (userId, amount) ->
                TransferView(
                    userId = userId,
                    nickname = users[userId]?.nickname ?: UNKNOWN,
                    profileImageUrl = users[userId]?.profileImageUrl,
                    amount = amount,
                )
            },
        )
    }

    companion object {
        private const val UNKNOWN = "(알 수 없음)"
        const val MSG_NOT_FOUND = "챌린지를 찾을 수 없어요"
        const val MSG_NOT_MINE = "내 챌린지가 아니에요"
    }
}

/** 요청자 기준 챌린지 상세 (계약 §2). */
data class ChallengeDetailView(
    val challengeId: Long,
    val status: ChallengeStatus,
    val challengeDate: String,
    val deadline: LocalDateTime,
    /** 내기 (point-bet 계약 §0.2). 컨트롤러가 `betType`·`betContent`·`betPoint` 3필드로 펼친다. */
    val bet: Bet,
    /** 판돈 = SIGNED 수 × betPoint (계약 §3). TEXT 면 null. */
    val pot: Long?,
    /** 계약서 본문에 실린 규칙 문장(G29 — 항상 CONTINUE 문장). 본문에 없으면(2명 · 계약서 없는 옛 행) null. */
    val ruleSentence: String?,
    /** 계약서 본문에 실린 정산 문장 (point-bet P15). `POINT` ⟺ non-null, `TEXT` · 계약서 없는 옛 행은 null. */
    val settlementSentence: String?,
    val canStartNow: Boolean,
    /** 나 → 신청자 → 초대 순. 거절자 포함 전원. */
    val participants: List<ParticipantView>,
    val contract: ContractView?,
    /** 이 판에서 나와 돈이 오간 사람과 내 관점 ± (point-ledger 계약 §6). 종료된 포인트 판만, 그 외 빈 목록. */
    val myTransfers: List<TransferView> = emptyList(),
)

/** `myTransfers[]` 한 항목 — 상대와 내 관점 금액(+ 받을 돈 / − 줄 돈). */
data class TransferView(
    val userId: Long,
    val nickname: String,
    val profileImageUrl: String?,
    val amount: Long,
)

data class ParticipantView(
    val userId: Long,
    val nickname: String,
    val profileImageUrl: String?,
    val isMe: Boolean,
    val isChallenger: Boolean,
    val response: ParticipantResponse,
    val mission: String?,
    /** 벡터 스트로크 JSON 문자열. null = 미서명. */
    val signature: String?,
    val signedAt: LocalDateTime?,
    val forfeited: Boolean,
    /** 서버 판정값. 판정 전 null — 진행 중 그룹의 기권자만 예외로 즉시 LOSE (G4). */
    val outcome: Outcome?,
    /** 정산으로 받은 포인트 (point-bet 계약 §0.4). TEXT · 정산 전 · 미서명 null, 정산된 판의 SIGNED 전원 non-null(0 포함). */
    val payout: Long?,
    /** 인증 행이 있는 참가자(시작된 챌린지의 서명자)만. */
    val verification: PartyVerificationView?,
)

data class ContractView(
    val content: String,
    val isFinalized: Boolean,
)
