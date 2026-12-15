package com.lwg.challenge.service.challenge

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.domain.user.UserRepository
import com.lwg.challenge.domain.verification.VerificationRepository
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.service.point.myNetTransfers
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime

/**
 * 홈 목록 단일 read 트랜잭션 — 진행 중 챌린지 + **최근 판정된 챌린지**.
 *
 * 쿼리 4개로 고정 (N+1 회피):
 *  1. challenges 조회 — 진행 중 (내가 서명한 당사자 + 기권 안 함 + status IN + ORDER BY deadline ASC)
 *  2. challenges 조회 — 최근 판정 (status = COMPLETED + completed_at > since, ORDER BY completed_at DESC)
 *  3. users 일괄 조회 (서명한 당사자 전원 닉네임)
 *  4. verifications 일괄 조회 (challenge_id IN N)
 *
 * 🔴 **3 개에서 4 개로 늘어난 것은 1 번을 확장하지 않고 2 번을 더했기 때문이다.** 두 목록은 정렬
 * 기준이 다르다(급한 순 vs 최신 순) — 한 쿼리로 합치면 `CASE` 정렬이 되고 읽을 수 없어진다
 * (`ChallengeRepository.findRecentlyCompletedByUser` KDoc). **3·4 번은 여전히 1회씩이다** —
 * 두 목록을 합친 뒤에 조회하므로 카드가 늘어도 쿼리는 늘지 않는다. 그게 이 클래스가 지키는 값이다.
 *
 * ## 🔴 왜 판정된 챌린지가 "홈" 에 섞이는가
 *
 * 판정되는 순간 카드가 사라지는데 **푸시도 없고 지난 챌린지 화면도 없다** — 결과에 도달할 경로가
 * 0 이 된다 (계약 §2.1). 그래서 [completedRetentionDays] 동안만 목록에 남긴다. 이건 정식 해법이
 * 아니라 시간벌기이며, 정식 해법(지난 챌린지 화면 + 조회 API)은 백로그에 있다.
 *
 * api-contract.md 의 1차 정책: 진행 중은 `IN_PROGRESS` 만. CONTRACT_SIGNING 등 확장 시
 * [ACTIVE_STATUSES] 만 수정.
 */
@Service
class ActiveChallengeService(
    private val userRepository: UserRepository,
    private val challengeRepository: ChallengeRepository,
    private val verificationRepository: VerificationRepository,
    private val clock: Clock,
    /**
     * 판정된 챌린지를 홈 목록에 남겨 두는 기간(일). 계약 §2.3 의 `N`.
     *
     * 값의 의미와 7일인 이유는 `application.yml` 의 `challenge.result.completed-retention-days`
     * 주석에 있다 — 여기서 되풀이하지 않는다. 코드가 아는 것은 *"이만큼 이전은 안 보여준다"* 뿐이다.
     */
    @Value("\${challenge.result.completed-retention-days}") private val completedRetentionDays: Long,
    /** `myNetTransfer` (point-ledger 계약 §7-1) — 내 BET_TRANSFER 합. */
    private val pointRepository: PointRepository,
) {

    @Transactional(readOnly = true)
    fun getActiveChallenges(userId: Long): List<ActiveChallengeView> {
        val inProgress: List<Challenge> = challengeRepository.findActiveByUser(userId, ACTIVE_STATUSES)
        // 시각은 반드시 주입된 Clock(KST) 으로 얻는다 — `completed_at` 과 같은 축이어야 한다 (ADR-0010).
        val since: LocalDateTime = LocalDateTime.now(clock).minusDays(completedRetentionDays)
        val recentlyCompleted: List<Challenge> =
            challengeRepository.findRecentlyCompletedByUser(userId, since)

        // 🔴 이어붙이는 순서가 곧 응답 순서다 — 진행 중(행동 대상)이 먼저, 결과(확인 대상)가 뒤다
        //    (계약 §2.3). 각 리스트의 내부 정렬은 저장소가 이미 보장한다.
        val challenges: List<Challenge> = inProgress + recentlyCompleted
        if (challenges.isEmpty()) return emptyList()

        // 서명한 당사자 전원의 닉네임 — 카드 수·인원과 무관하게 쿼리 1회.
        val usersById = userRepository.findAllByIds(challenges.flatMap { c -> c.signed.map { it.userId } }.toSet())

        val challengeIds: List<Long> = challenges.mapNotNull { it.id }
        val verificationStatusByKey: Map<Pair<Long, Long>, VerificationStatus> =
            verificationRepository.findAllByChallengeIds(challengeIds)
                .associate { v -> (v.challengeId to v.userId) to v.status }

        // point-ledger §7-1 — 종료된 포인트 판만 값이 있다(쿼리 1회).
        val netTransfers: Map<Long, Long> = pointRepository.myNetTransfers(userId, challenges)

        return challenges.map { c ->
            val challengeId: Long = c.id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다")
            val me = c.participantOf(userId) ?: error("조회된 challenge 의 참가자가 아니다 (challengeId=$challengeId)")
            ActiveChallengeView(
                challengeId = challengeId,
                status = c.status,
                // 🔴 판정 규칙을 여기서 새로 쓰지 않는다 — 판정 배치가 저장한 내 outcome 을 그대로 낸다.
                myResult = me.outcome,
                // 미션은 서명과 함께 채워진다. 수동 시드 등으로 비어 있어도 응답이 깨지지 않도록 빈 문자열로 둔다.
                myMission = me.mission.orEmpty(),
                myVerificationStatus = verificationStatusByKey[challengeId to userId] ?: VerificationStatus.PENDING,
                // 🔴 1:1 도 같은 모양(원소 1개) — 인원으로 응답 갈래를 만들지 않는다 (계약 §10).
                others = c.orderedFor(userId).drop(1).filter { it.response == ParticipantResponse.SIGNED }.map { o ->
                    ActiveOtherView(
                        userId = o.userId,
                        nickname = usersById[o.userId]?.nickname ?: UNKNOWN_OPPONENT,
                        // 3명+ 카드의 미니 아바타 스택(design §5.3). 카카오 프로필이 없으면 null.
                        profileImageUrl = usersById[o.userId]?.profileImageUrl,
                        mission = o.mission.orEmpty(),
                        verificationStatus = verificationStatusByKey[challengeId to o.userId] ?: VerificationStatus.PENDING,
                        forfeited = o.forfeited,
                    )
                },
                deadline = c.deadline,
                bet = c.bet,
                // 서버가 확정한 내 지급액 그대로(계약 §0.3) — TEXT · 정산 전(IN_PROGRESS) null.
                myPayout = me.payout,
                myNetTransfer = netTransfers[challengeId],
            )
        }
    }

    companion object {
        private val ACTIVE_STATUSES: Set<ChallengeStatus> = setOf(ChallengeStatus.IN_PROGRESS)
        private const val UNKNOWN_OPPONENT = "(알 수 없음)"
    }
}

/**
 * 현재 사용자 시점에서 정리된 홈 카드 한 건 — 진행 중이거나 **최근 판정된** 챌린지다.
 * verification row 가 없는 경우 PENDING.
 */
data class ActiveChallengeView(
    val challengeId: Long,
    /** `IN_PROGRESS` 또는 `COMPLETED` 둘 중 하나만 담긴다 — 이 서비스가 그 둘만 조회한다. */
    val status: ChallengeStatus,
    /** 내 시점 결과. `IN_PROGRESS` 면 null — 진행 중 목록에는 내가 기권한 챌린지가 없다(저장소 KDoc). */
    val myResult: Outcome?,
    val myMission: String,
    val myVerificationStatus: VerificationStatus,
    /** 서명한 나머지 전원, 신청자 → 초대 순 (계약 §10). */
    val others: List<ActiveOtherView>,
    val deadline: LocalDateTime,
    /** 내기 (point-bet 계약 §0.2). 컨트롤러가 3필드로 펼친다. */
    val bet: Bet,
    /** 내가 정산으로 받은 포인트 (계약 §0.4). TEXT · 정산 전 null, 정산 후 non-null(0 포함). */
    val myPayout: Long?,
    /** 이 판에서 내 장부 변화 합 = 내 BET_TRANSFER 합 (point-ledger §7-1). null ⟺ TEXT 또는 종료 전. */
    val myNetTransfer: Long? = null,
)

data class ActiveOtherView(
    val userId: Long,
    val nickname: String,
    val profileImageUrl: String?,
    val mission: String,
    val verificationStatus: VerificationStatus,
    val forfeited: Boolean,
)
