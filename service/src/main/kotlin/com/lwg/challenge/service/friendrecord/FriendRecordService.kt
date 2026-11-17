package com.lwg.challenge.service.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.friend.FriendshipRepository
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.friendrecord.FriendChallengeRepository
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserRepository
import com.lwg.challenge.domain.user.UserStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 친구와의 전적 — 스코어·진행 중([getRecord]) / 지난 챌린지 커서 목록([getChallenges])
 * (friend-record T-B1·T-B2, api-contract §1·§2).
 *
 * ## 🔴 스코어는 `challenges` 직접 집계 + [ChallengeVerdict.outcomeFor] 투영이다
 *
 * `friend_records` 를 읽지 않는다 — `losses` 가 `LOSE` 와 `BOTH_LOSE` 를 합쳐 세서, `friendWins` 와
 * `bothLose` 를 가르려면 `bothLose = (A→B).losses − (B→A).wins` 라는 **판정 규칙 밖의 파생식**이
 * 필요하다. 근거 전문은 계약 §1 *"스코어 출처"*.
 *
 * 각 집계 행을 **내 관점과 친구 관점 각각으로** `outcomeFor` 에 넣는다. `friendWins` 는 *"내 LOSE 의 수"*
 * 가 아니라 *"친구 관점 WIN 의 수"* 다 — 1:1 에서 둘이 같다는 것은 `outcomeFor` 의 성질이지 여기서
 * 새로 세울 규칙이 아니다. 그 성질이 깨지면 불변식 테스트(`FriendRecordServiceTest`)가 잡는다.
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
    private val clock: Clock,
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
                .map { it.toOngoingView(me) },
        )
    }

    @Transactional(readOnly = true)
    fun getChallenges(me: Long, friendId: Long, nextChallengeId: Long?, size: Int): FriendChallengePage {
        requireFriend(me, friendId)

        // 🔴 size + 1 — 초과분 1건의 존재가 곧 "다음 페이지가 있다" 다 (`NotificationQueryService` 와 같은 방식).
        val rows: List<Challenge> = friendChallengeRepository.findCompletedPage(me, friendId, nextChallengeId, size + 1)
        val hasMore: Boolean = rows.size > size

        return FriendChallengePage(
            challenges = rows.take(size).map { it.toCompletedView(me) },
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

    private fun scoreOf(me: Long, friendId: Long): FriendScore {
        var myWins = 0
        var friendWins = 0
        var draws = 0
        var bothLose = 0
        friendChallengeRepository.countCompletedResults(me, friendId).forEach { row ->
            val iAmChallenger: Boolean = row.challengerId == me
            // 🔴 환산은 outcomeFor 호출이 전부다 — 승패 규칙을 여기 `when (result)` 로 다시 쓰지 않는다.
            when (ChallengeVerdict.outcomeFor(row.result, isChallenger = iAmChallenger)) {
                Outcome.WIN -> myWins += row.count
                Outcome.DRAW -> draws += row.count
                Outcome.BOTH_LOSE -> bothLose += row.count
                // 내 패배는 친구 관점에서 센다(아래) — 여기서 세면 같은 건을 두 번 다루게 된다.
                Outcome.LOSE -> Unit
            }
            if (ChallengeVerdict.outcomeFor(row.result, isChallenger = !iAmChallenger) == Outcome.WIN) {
                friendWins += row.count
            }
        }
        return FriendScore(myWins = myWins, friendWins = friendWins, draws = draws, bothLose = bothLose)
    }

    private fun Challenge.toOngoingView(me: Long): FriendOngoingView {
        val sentByMe: Boolean = challengerId == me
        return FriendOngoingView(
            challengeId = id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다"),
            status = status,
            sentByMe = sentByMe,
            deadline = deadline,
            // opponentMission 은 수락 때 채워진다 — PENDING 이면 null 이고 그게 계약값이다(빈 문자열로 바꾸지 않는다).
            myMission = if (sentByMe) challengerMission else opponentMission,
            friendMission = if (sentByMe) opponentMission else challengerMission,
            bet = betContent,
        )
    }

    private fun Challenge.toCompletedView(me: Long): FriendChallengeView {
        val challengeId: Long = id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다")
        val isChallenger: Boolean = challengerId == me
        // COMPLETED 는 수락을 거쳤다 — opponentMission 이 비면 데이터 이상이고, 보관함과 같이 빈 문자열로 둔다
        // (`ChallengeHistoryService` 와 같은 처리).
        val acceptedOpponentMission: String = opponentMission.orEmpty()
        val result = result ?: error("COMPLETED 인 challenge 의 result 는 null 일 수 없습니다: id=$challengeId")
        return FriendChallengeView(
            challengeId = challengeId,
            challengeDate = challengeDate,
            myMission = if (isChallenger) challengerMission else acceptedOpponentMission,
            friendMission = if (isChallenger) acceptedOpponentMission else challengerMission,
            bet = betContent,
            myResult = ChallengeVerdict.outcomeFor(result, isChallenger),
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
    val deadline: LocalDateTime,
    val myMission: String?,
    val friendMission: String?,
    val bet: String,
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
    val bet: String,
    val myResult: Outcome,
)
