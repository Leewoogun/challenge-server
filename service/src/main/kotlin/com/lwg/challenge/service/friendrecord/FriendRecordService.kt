package com.lwg.challenge.service.friendrecord

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.friend.FriendshipRepository
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.friendrecord.FriendChallengeRepository
import com.lwg.challenge.domain.friendrecord.PairOutcome
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserRepository
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.domain.verification.VerificationRepository
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.service.point.myNetTransfers
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 친구와의 전적 — 스코어·진행 중([getRecord]) / 지난 챌린지 커서 목록([getChallenges])
 * (friend-record T-B1·T-B2, api-contract §1·§2).
 *
 * ## 🔴 스코어는 원천(참가자 행) 집계 + **쌍 결과**([PairOutcome], G6)다
 *
 * `friend_records` 를 읽지 않는다(V15 에서 삭제, G14). 근거 전문은 friend-record 계약 §1 *"스코어 출처"*.
 *
 * 각 판을 **내 관점과 친구 관점 각각으로** 센다. `friendWins` 는 *"내 LOSE 의 수"* 가 아니라 *"친구 관점 WIN 의
 * 수"* 다 — 쌍 판정에서 둘이 같다는 것은 판정 함수의 성질이지 여기서 새로 세울 규칙이 아니다. 그 성질이 깨지면
 * 불변식 테스트(`FriendRecordServiceTest`)가 잡는다.
 *
 * ## 접근 규칙 — 한 문구 705
 *
 * 없는 사용자 / 나 자신 / 친구 아님 / ACTIVE 아님을 **같은 예외·같은 문구**로 거부한다. 존재 여부를
 * 새지 않는 것은 챌린지 생성의 상대 검증(`ChallengeCommandService`)과 같은 방침이다. 705 인 이유는
 * 계약 §1 에러 표(화면 진입 조회가 실패하면 그릴 것이 없다).
 */
@Service
class FriendRecordService(
    private val userRepository: UserRepository,
    private val friendshipRepository: FriendshipRepository,
    private val friendChallengeRepository: FriendChallengeRepository,
    /** 쌍 판정(G6)의 입력 — 그 판에서 누가 인증했는가. */
    private val verificationRepository: VerificationRepository,
    private val clock: Clock,
    /** `myNetTransfer` (point-ledger 계약 §7-1) — 내 BET_TRANSFER 합. */
    private val pointRepository: PointRepository,
) {

    @Transactional(readOnly = true)
    fun getRecord(me: Long, friendId: Long): FriendRecordSummary {
        val friend: User = requireFriend(me, friendId)

        return FriendRecordSummary(
            friend = FriendProfile(
                userId = friendId,
                nickname = friend.nickname,
                profileImageUrl = friend.profileImageUrl,
            ),
            score = scoreOf(me, friendId),
            ongoing = friendChallengeRepository
                // 만료 판정 기준 — 주입된 Clock(KST) 이 정본이다.
                .findOngoing(me, friendId, LocalDateTime.now(clock))
                .map { it.toOngoingView(me, friendId) },
        )
    }

    @Transactional(readOnly = true)
    fun getChallenges(me: Long, friendId: Long, nextChallengeId: Long?, size: Int): FriendChallengePage {
        requireFriend(me, friendId)

        // 🔴 size + 1 — 초과분 1건의 존재가 곧 "다음 페이지가 있다" 다 (`NotificationQueryService` 와 같은 방식).
        val rows: List<Challenge> = friendChallengeRepository.findCompletedPage(me, friendId, nextChallengeId, size + 1)
        val hasMore: Boolean = rows.size > size
        val page = rows.take(size)
        val verified = verifiedUsersByChallenge(page)
        // point-ledger §7-1 — 종료된 포인트 판만 값이 있다(쿼리 1회).
        val netTransfers = pointRepository.myNetTransfers(me, page)

        return FriendChallengePage(
            challenges = page.map { it.toCompletedView(me, friendId, verified[it.id].orEmpty()).copy(myNetTransfer = netTransfers[it.id]) },
            // 🔴 값은 **초과분 1건(= 다음 페이지 첫 항목)의 id** — 이번 페이지 마지막 id 가 아니다.
            //    isPageEnd 는 이 값에서 파생된다([FriendChallengePage.isPageEnd]) — 끝 신호의 출처는 hasMore 하나다.
            nextChallengeId = if (hasMore) {
                rows[size].id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다")
            } else {
                null
            },
        )
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun requireFriend(me: Long, friendId: Long): User {
        if (me == friendId) throw OneButtonDialogException(MSG_FRIEND_NOT_FOUND)
        val friend: User = userRepository.findById(friendId)
            ?: throw OneButtonDialogException(MSG_FRIEND_NOT_FOUND)
        if (friend.status != UserStatus.ACTIVE) throw OneButtonDialogException(MSG_FRIEND_NOT_FOUND)
        // 어느 방향이든 ACCEPTED 면 친구 — `ChallengeCommandService.isFriend` 와 같은 판정.
        val isFriend = friendshipRepository.findBetween(me, friendId).any { it.status == FriendshipStatus.ACCEPTED }
        if (!isFriend) throw OneButtonDialogException(MSG_FRIEND_NOT_FOUND)
        return friend
    }

    /**
     * 🔴 스코어는 **쌍 결과**(G6)다 — 지난 목록 카드의 `myResult` 와 같은 함수([PairOutcome])·같은 술어의 집합이라
     * *"스코어 합 == 목록 건수"* 가 구조로 성립한다. 그룹 결과(참가자 `outcome`)를 세면 그룹 승자 둘이 서로를
     * 이긴 판이 된다.
     */
    private fun scoreOf(me: Long, friendId: Long): FriendScore {
        val completed = friendChallengeRepository.findAllCompleted(me, friendId)
        val verified = verifiedUsersByChallenge(completed)
        var myWins = 0
        var friendWins = 0
        var draws = 0
        var bothLose = 0
        completed.forEach { c ->
            val (mine, friends) = PairOutcome.of(c, me, friendId, verified[c.id].orEmpty())
            when (mine) {
                Outcome.WIN -> myWins++
                Outcome.DRAW -> draws++
                Outcome.BOTH_LOSE -> bothLose++
                // 내 패배는 친구 관점에서 센다(아래) — 여기서 세면 같은 건을 두 번 다루게 된다.
                Outcome.LOSE -> Unit
            }
            if (friends == Outcome.WIN) friendWins++
        }
        return FriendScore(myWins = myWins, friendWins = friendWins, draws = draws, bothLose = bothLose)
    }

    /**
     * 챌린지별 인증한 사람. **3명 이상 판만** 조회한다 — 2명 판은 저장된 outcome 이 곧 쌍 결과라 쓰지 않는다
     * ([PairOutcome] KDoc). 3명 이상이 없으면 쿼리를 걸지 않는다.
     */
    private fun verifiedUsersByChallenge(challenges: List<Challenge>): Map<Long?, Set<Long>> {
        val groupIds = challenges.filter { it.signed.size > 2 }.mapNotNull { it.id }
        if (groupIds.isEmpty()) return emptyMap()
        return verificationRepository.findAllByChallengeIds(groupIds)
            .filter { it.status == VerificationStatus.VERIFIED }
            .groupBy({ it.challengeId as Long? }, { it.userId })
            .mapValues { (_, ids) -> ids.toSet() }
    }

    private fun Challenge.toOngoingView(me: Long, friendId: Long): FriendOngoingView {
        return FriendOngoingView(
            challengeId = id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다"),
            status = status,
            sentByMe = challengerId == me,
            // 진행 중 목록은 거절자를 싣지 않으므로 SIGNED 또는 WAITING 이다.
            myResponse = checkNotNull(participantOf(me)) { "조회된 challenge 의 참가자가 아니다 (challengeId=$id)" }.response,
            deadline = deadline,
            // 미션은 서명 때 채워진다 — 아직 서명 전이면 null 이고 그게 계약값이다(빈 문자열로 바꾸지 않는다).
            myMission = participantOf(me)?.mission,
            friendMission = participantOf(friendId)?.mission,
            bet = bet,
            participantCount = participants.count { !it.rejected },
        )
    }

    private fun Challenge.toCompletedView(me: Long, friendId: Long, verifiedUserIds: Set<Long>): FriendChallengeView {
        val challengeId: Long = id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다")
        return FriendChallengeView(
            challengeId = challengeId,
            challengeDate = challengeDate,
            // COMPLETED 는 둘 다 서명을 거쳤다 — 미션이 비면 데이터 이상이고, 보관함과 같이 빈 문자열로 둔다.
            myMission = participantOf(me)?.mission.orEmpty(),
            friendMission = participantOf(friendId)?.mission.orEmpty(),
            bet = bet,
            // 🔴 쌍 결과(G6) — 스코어와 같은 함수다. 그룹 결과를 그리면 스코어 합과 목록이 어긋난다(design §6.2).
            myResult = PairOutcome.of(this, me, friendId, verifiedUserIds).first,
            participantCount = signed.size,
        )
    }

    companion object {
        const val MSG_FRIEND_NOT_FOUND = "친구를 찾을 수 없어요"
    }
}

data class FriendRecordSummary(
    val friend: FriendProfile,
    val score: FriendScore,
    val ongoing: List<FriendOngoingView>,
)

data class FriendProfile(
    val userId: Long,
    val nickname: String,
    val profileImageUrl: String?,
)

/** 4값 모두 서버 확정 — 앱은 이걸로 다른 값을 파생하지 않는다 (계약 §1). */
data class FriendScore(
    val myWins: Int,
    val friendWins: Int,
    val draws: Int,
    val bothLose: Int,
)

data class FriendOngoingView(
    val challengeId: Long,
    /** `PENDING` | `IN_PROGRESS` 만 (계약 §1 — 닫힌 2값). */
    val status: ChallengeStatus,
    /** 내가 challenger 인가. 앱이 미션 null 로 방향을 역산하지 않게 하는 값이다. */
    val sentByMe: Boolean,
    /**
     * 내 응답 — `SIGNED` | `WAITING` (G27). 탭 목적지: `WAITING` 이면 맹세 화면, 그 외는 상세. 그룹에서는 *"내가 신청자가
     * 아니다"* 가 *"내가 서명할 차례다"* 를 뜻하지 않아 `sentByMe` 만으로는 목적지가 정해지지 않는다.
     */
    val myResponse: ParticipantResponse,
    val deadline: LocalDateTime,
    val myMission: String?,
    val friendMission: String?,
    /** 내기 (point-bet 계약 §0.2·§8). 지급액은 내리지 않는다. */
    val bet: Bet,
    /** 나 포함, 거절자 제외 인원 (group-challenge 계약 §12). 1:1 = 2. */
    val participantCount: Int,
)

data class FriendChallengePage(
    val challenges: List<FriendChallengeView>,
    /** 다음 페이지 첫 항목의 id. 끝이면 null. */
    val nextChallengeId: Long?,
) {
    /**
     * 🔴 불변식 `isPageEnd == (nextChallengeId == null)` — **저장하지 않고 파생한다.**
     * 두 값을 따로 계산하면 끝 신호 두 개가 어긋날 수 있다 (ADR-0014).
     */
    val isPageEnd: Boolean
        get() = nextChallengeId == null
}

data class FriendChallengeView(
    val challengeId: Long,
    val challengeDate: LocalDate,
    val myMission: String,
    val friendMission: String,
    /** 내기 (point-bet 계약 §0.2·§8). 지급액은 내리지 않는다. */
    val bet: Bet,
    /** 그 친구와의 **쌍 결과** (G6). */
    val myResult: Outcome,
    /** 그 판의 서명한 당사자 수. 3 이상이면 카드에 `{n}명 챌린지` 라벨 (design §6.2). */
    val participantCount: Int,
    /** 이 판에서 내 장부 변화 합 = 내 BET_TRANSFER 합 (point-ledger §7-1). POINT 면 non-null(0 포함), TEXT 면 null. */
    val myNetTransfer: Long? = null,
)
