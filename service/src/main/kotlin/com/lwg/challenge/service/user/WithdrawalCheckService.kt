package com.lwg.challenge.service.user

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.domain.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 탈퇴 전 확인 (point-ledger 계약 §5.1, spec L11~L13). `GET /users/me/withdrawal-check` 와 `DELETE /users/me` 의 검사가
 * **이 한 함수([check])** 를 쓴다 — 사전 확인 화면과 실제 거부가 같은 판정이다.
 *
 * - `PAYABLE`(L11) — 줄 돈(장부 음수)이 있다 → 차단
 * - `POINT_GAME_IN_PROGRESS`(L13) — 내가 **서명한** PENDING·IN_PROGRESS 포인트 판이 있다(기권했어도 판이 끝나기 전이면 포함 —
 *   종료 정산에서 낼 돈이 생긴다) → 차단. 텍스트 판은 point-bet O2·O3 그대로라 보지 않는다.
 * - 받을 돈(L12)은 차단이 아니라 **포기 확인** — `blockers` 에 넣지 않고 `receivables` 로 준다.
 *
 * 서명한 진행·대기 판은 원장으로 찾는다 — 판돈이 아직 묶인(BET_LOCK 이 있고 해제·환불이 없는) 판이 정확히 그것이다(point-bet I3).
 * 챌린지 상태로 한 번 더 거른다(레거시 BET_PAYOUT 판 등 방어).
 */
@Service
class WithdrawalCheckService(
    private val pointRepository: PointRepository,
    private val challengeRepository: ChallengeRepository,
    private val userRepository: UserRepository,
) {

    @Transactional(readOnly = true)
    fun check(me: Long): WithdrawalCheckView {
        val balances = pointRepository.friendBalancesOf(me).filterValues { it != 0L }
        val users = userRepository.findAllByIds(balances.keys)
        fun amountsOf(selector: (Long) -> Boolean, abs: (Long) -> Long) = balances
            .filterValues(selector)
            .map { (friendId, b) ->
                WithdrawalAmountView(
                    userId = friendId,
                    nickname = users[friendId]?.nickname ?: UNKNOWN_NICKNAME,
                    profileImageUrl = users[friendId]?.profileImageUrl,
                    amount = abs(b),
                )
            }
            .sortedWith(compareByDescending<WithdrawalAmountView> { it.amount }.thenBy { it.userId })

        val payables = amountsOf({ it < 0 }, { -it })
        val receivables = amountsOf({ it > 0 }, { it })

        val activePoint = pointRepository.findLockedChallengeIds(me)
            .mapNotNull { challengeRepository.findById(it) }
            .filter { c ->
                c.bet is Bet.Point &&
                    c.status in ACTIVE_STATUSES &&
                    c.participantOf(me)?.response == ParticipantResponse.SIGNED
            }
            .sortedByDescending { it.id }
            .map { c ->
                ActivePointChallengeView(
                    challengeId = c.id ?: error("영속 챌린지 id 는 null 일 수 없다"),
                    // §2 와 같은 서버 문자열 — 내 미션 그대로.
                    title = c.participantOf(me)?.mission.orEmpty(),
                    status = c.status,
                )
            }

        val blockers = buildList {
            if (payables.isNotEmpty()) add(WithdrawalBlocker.PAYABLE)
            if (activePoint.isNotEmpty()) add(WithdrawalBlocker.POINT_GAME_IN_PROGRESS)
        }
        return WithdrawalCheckView(
            blockers = blockers,
            payables = payables,
            activePointChallenges = activePoint,
            receivables = receivables,
            receivableTotal = receivables.sumOf { it.amount },
        )
    }

    /**
     * `DELETE /users/me` 의 거부 — 계약 §5.2 순서대로 705: 줄 돈 → 서명한 진행·대기 포인트 판 → 받을 돈 미포기.
     * @return 통과한 확인 결과(포기할 받을 돈 목록에 쓴다)
     */
    @Transactional(readOnly = true)
    fun requireWithdrawable(me: Long, forfeitReceivables: Boolean): WithdrawalCheckView {
        val v = check(me)
        if (WithdrawalBlocker.PAYABLE in v.blockers) throw OneButtonDialogException(MSG_PAYABLE)
        if (WithdrawalBlocker.POINT_GAME_IN_PROGRESS in v.blockers) throw OneButtonDialogException(MSG_POINT_GAME)
        if (v.receivables.isNotEmpty() && !forfeitReceivables) throw OneButtonDialogException(MSG_RECEIVABLE)
        return v
    }

    companion object {
        private val ACTIVE_STATUSES = setOf(ChallengeStatus.PENDING, ChallengeStatus.IN_PROGRESS)
        private const val UNKNOWN_NICKNAME = "(알 수 없음)"

        // ── 사용자 노출 문구 (point-ledger 계약 §5.2. 변경 시 계약 + 테스트 동시 수정) ──
        const val MSG_PAYABLE = "정산 후 탈퇴할 수 있어요"
        const val MSG_POINT_GAME = "진행 중인 포인트 내기가 끝난 뒤 탈퇴할 수 있어요"
        const val MSG_RECEIVABLE = "받을 돈을 포기해야 탈퇴할 수 있어요"
    }
}

/** 계약 §5.1 `blockers[]` — 서버가 정한 차단 사유. 받을 돈은 차단이 아니다(포기 확인). */
enum class WithdrawalBlocker { PAYABLE, POINT_GAME_IN_PROGRESS }

data class WithdrawalCheckView(
    val blockers: List<WithdrawalBlocker>,
    /** 줄 돈 — 금액은 양수(|balance|), 금액 큰 순 → userId 오름차순. */
    val payables: List<WithdrawalAmountView>,
    /** 서명한 PENDING·IN_PROGRESS 포인트 판, id DESC. */
    val activePointChallenges: List<ActivePointChallengeView>,
    /** 받을 돈 — 금액 큰 순 → userId 오름차순. */
    val receivables: List<WithdrawalAmountView>,
    val receivableTotal: Long,
) {
    val canWithdraw: Boolean get() = blockers.isEmpty()
}

data class WithdrawalAmountView(
    val userId: Long,
    val nickname: String,
    val profileImageUrl: String?,
    val amount: Long,
)

data class ActivePointChallengeView(
    val challengeId: Long,
    val title: String,
    /** PENDING(시작 대기) / IN_PROGRESS(진행 중). */
    val status: ChallengeStatus,
)
