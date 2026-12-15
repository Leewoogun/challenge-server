package com.lwg.challenge.service.point

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.point.PointPolicy
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.domain.point.PointSettlement
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

/**
 * 포인트 차감·환불·정산·가입 지급의 **유일한 오케스트레이션 지점** (point-bet, 계획 D3).
 *
 * ## 🔴 모든 메서드가 `MANDATORY` 다 — 호출부 트랜잭션 밖에서는 부를 수 없다
 *
 * 포인트 이동은 상태 전이(생성·수락·파기·취소·만료·탈퇴·판정)와 **같은 트랜잭션**이어야 한다(계약 백엔드측 주의사항).
 * 이 빈이 자기 트랜잭션을 열면 *"챌린지는 롤백됐는데 포인트는 빠졌다"* 가 가능해진다. `MANDATORY` 는 바깥 트랜잭션이
 * 없으면 즉시 `IllegalTransactionStateException` 을 던져 그 실수를 구조로 막는다.
 *
 * ## 🔴 잠금 순서 (계획 D5)
 *
 * 호출부는 챌린지 행을 먼저 잠근 뒤 여기를 부른다. 여러 사람을 움직이는 메서드([refundSigned], [settle])는
 * `userId` 오름차순으로 사용자 행을 잡는다 — [refundSigned] 는 조건부 UPDATE 순서로, [settle] 은 먼저
 * [PointRepository.lockUsers] 로. 모든 다인 경로가 같은 순서가 된다(교착 없음).
 *
 * ## 분배 계산을 여기서 하지 않는다
 *
 * 누가 누구에게 얼마를 내는지는 [PointSettlement.distribute] 가 정한다(L4·L5). 이 클래스는 그 결과를 원장과 모델에 옮길 뿐이다.
 */
@Service
class PointService(
    private val pointRepository: PointRepository,
) {

    private val log = LoggerFactory.getLogger(PointService::class.java)

    /**
     * 서명자 1명의 판돈 차감 + `BET_LOCK` 원장 1행 (생성 = 신청자, 수락 = 수락자).
     *
     * 잔액 검사와 차감은 한 문장이다(계약 §9). 부족하면 아무것도 쓰지 않고 false — 어떤 예외로 바꿀지는
     * 호출부가 정한다(생성 700 / 수락 705, 문구 동일). L19 — 잔액이 음수(SETTLE 뒤)면 어떤 금액도 걸 수 없다(같은 조건·문구).
     *
     * @return 차감했으면 true, 잔액 부족(또는 사용자 행 없음)이면 false
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lockStake(challengeId: Long, bet: Bet.Point, userId: Long, at: LocalDateTime): Boolean =
        pointRepository.change(userId, challengeId, PointReason.BET_LOCK, -bet.amount, at)

    /**
     * 사람마다 "현재 잔액 ≥ [amount]" 인지 (notification-landing N7 — §1 조회·§2 생성 검증 공통 판정).
     *
     * 경계는 수락 차감 조건(`points − amount ≥ 0`)과 같다 — 같으면 걸 수 있다. 잔액이 음수(L19)면 언제나 false. 사용자 행이 없으면 false.
     * **잠그지 않는다**(조회). 생성과 수락 사이의 변동은 수락의 조건부 차감(705)이 막는다(계약 §2).
     *
     * 🔴 잔액 숫자는 이 메서드 밖으로 나가지 않는다 — 불리언만 돌려준다(계약 §0).
     *
     * @return [userIds] 의 각 id → 걸 수 있으면 true. 입력 순서를 보존한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun canAfford(userIds: List<Long>, amount: Long): Map<Long, Boolean> {
        val balances = pointRepository.balancesOf(userIds)
        return userIds.associateWith { id -> (balances[id] ?: return@associateWith false) >= amount }
    }

    /**
     * 파기·취소·만료·탈퇴 삭제 — [challenges] 각각의 `SIGNED` 전원에게 `BET_REFUND`(+betPoint) (계약 §5).
     * TEXT 챌린지는 건너뛴다.
     *
     * 금액은 `betPoint` 다 — 서명 시 `BET_LOCK` 금액과 구조상 같다(전원 같은 금액 P5, 생성 후 betPoint 불변).
     * 실행 순서는 `(userId, challengeId)` 오름차순(D5).
     *
     * @throws IllegalStateException 환불이 영향 행 0 이면(사용자 행 없음) — 트랜잭션을 롤백시킨다.
     *   양수 증가는 잔액 조건에 걸리지 않으므로 정상 흐름에서 도달하지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun refundSigned(challenges: Collection<Challenge>, at: LocalDateTime) {
        val refunds = challenges.flatMap { c ->
            val bet = c.bet as? Bet.Point ?: return@flatMap emptyList()
            val challengeId = checkNotNull(c.id) { "저장되지 않은 챌린지는 환불 대상이 아니다" }
            c.signed.map { Refund(userId = it.userId, challengeId = challengeId, amount = bet.amount) }
        }.sortedWith(compareBy({ it.userId }, { it.challengeId }))

        refunds.forEach { r ->
            check(pointRepository.change(r.userId, r.challengeId, PointReason.BET_REFUND, r.amount, at)) {
                "환불 실패 — 사용자 행이 없다 (userId=${r.userId}, challengeId=${r.challengeId})"
            }
        }
        if (refunds.isNotEmpty()) {
            log.info("포인트 환불: {}건 (challengeIds={})", refunds.size, refunds.map { it.challengeId }.distinct())
        }
    }

    /**
     * 판정이 끝난 챌린지를 정산한다 (point-ledger L4·L5·L19, 계약 §6). TEXT 면 [completed] 를 그대로 돌려준다.
     *
     * - 입력은 `SIGNED` 참가자의 `outcome`·`forfeited`(문서 순서)와 betPoint 뿐 — 판정 규칙을 다시 보지 않는다.
     *   누가 누구에게 얼마를 내는지는 [PointSettlement.distribute] 가 정한다.
     * - 소멸이 없다 — `challenges.burned_point` 는 V19 에서 지워졌다.
     * - 반환값은 `SIGNED` 전원 `payout`(0 포함, = 내 RELEASE + 내 TRANSFER 합) 이 채워진 **사본**이다. 저장은 호출부가 한다.
     *
     * ## 🔴 판정은 절대 실패하지 않는다 — 잔액이 음수인 서명자가 있어도 (L19)
     *
     * "받았어요"(SETTLE) 로 잔액이 음수가 된 사람이 진행 중이던 판에서 질 수 있다. 예전 순서(RELEASE → 조건부 TRANSFER −x)는
     * 잔액 −30,000 · 판돈 20,000 인 낸 사람에서 RELEASE 뒤 −10,000 이라 −20,000 차감이 조건에 걸려 판정 전체가 롤백됐다.
     *
     * 근거(도메인 검사 [checkNetNonNegative]): 사람마다 이 판의 순변화 = `+betPoint(RELEASE) + Σ받음 − Σ냄 ≥ 0`
     * (낸 사람은 정확히 betPoint 를 내 0, 받는 사람은 betPoint 이상). 그래서 **판 종료로 잔액이 판정 전보다 낮아지지 않는다.**
     * 그 위에서 원장 행 순서를 사람마다 판정 전 잔액 B(잠근 뒤 읽음)로 고른다 — 어떤 TRANSFER 행도 잔액을 0 이상에서 음수로
     * **새로** 내리지 않게(I1: 그런 행은 SETTLE 받는 쪽뿐):
     *
     *  0. 서명자 전원 행 잠금(**userId 오름차순**, D5) → 잔액 B 읽기. 이후 쓰기는 이미 잡은 행만 건드려 순서가 잠금에 영향이 없다.
     *  1. B ≥ 0 인 사람: `BET_RELEASE`(+betPoint) 먼저 — 그다음 낸 −x 들이 `B + betPoint − Σx ≥ B ≥ 0` 이라 음수로 가지 않는다.
     *  2. 흐름마다 `BET_TRANSFER` 두 줄 — 받는 사람 +x(`change`, 증가는 항상) / 낸 사람 −x([PointRepository.debitTransferPayer] —
     *     "이미 음수이거나 빼도 0 이상" 조건. B ≥ 0 이면 1 덕분에 0 이상, B < 0 이면 아직 해제 전이라 음수 → 항상 통과).
     *  3. B < 0 인 사람: `BET_RELEASE` 를 **흐름 뒤에** — 음수 → (더 음수) → B 이상으로 올라와, 0 이상→음수 행이 생기지 않는다.
     *     (RELEASE 를 먼저 쓰면 B = −10,000 · 판돈 20,000 인 낸 사람이 +10,000 → −10,000 으로 TRANSFER 행에서 0 을 가로지른다.)
     *
     * B ≥ 0 인 사람만 있으면 원장 순서는 예전과 같다(RELEASE userId 오름차순 → 흐름).
     *
     * 멱등: 호출부 [com.lwg.challenge.service.challenge.ChallengeJudgementService.judge] 의 상태 가드(IN_PROGRESS 만) +
     * 원장 부분 유니크(RELEASE 1회 · 쌍당 TRANSFER 1행).
     *
     * @param completed `COMPLETED` 이고 서명자 outcome 이 전부 채워진 챌린지
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun settle(completed: Challenge, at: LocalDateTime): Challenge {
        val bet = completed.bet as? Bet.Point ?: return completed
        check(completed.status == ChallengeStatus.COMPLETED) {
            "판정이 끝난 챌린지만 정산한다 (challengeId=${completed.id}, status=${completed.status})"
        }
        val challengeId = checkNotNull(completed.id) { "저장되지 않은 챌린지는 정산 대상이 아니다" }
        val signed = completed.signed
        val stakes = signed.map { p ->
            PointSettlement.Stake(
                outcome = checkNotNull(p.outcome) { "서명자 outcome 이 없다 (challengeId=$challengeId, userId=${p.userId})" },
                forfeited = p.forfeited,
            )
        }
        val result = PointSettlement.distribute(stakes, bet.amount)
        val userIds = signed.map { it.userId }
        checkNetNonNegative(result, userIds, bet.amount, challengeId)

        // 0. 잠금(오름차순) → 판정 전 잔액.
        pointRepository.lockUsers(userIds)
        val before = pointRepository.balancesOf(userIds)
        val (nonNegative, negative) = userIds.sorted().partition { id ->
            checkNotNull(before[id]) { "정산 대상 사용자 행이 없다 (userId=$id, challengeId=$challengeId)" } >= 0
        }

        // 1. B ≥ 0 — 묶임 해제 먼저.
        nonNegative.forEach { release(it, challengeId, bet.amount, at) }
        // 2. 쌍별 흐름 — 받는 쪽 +x 먼저, 낸 쪽 −x(새 음수 금지 조건).
        result.transfers.forEach { t ->
            val payer = userIds[t.payerIndex]
            val receiver = userIds[t.receiverIndex]
            check(pointRepository.change(receiver, challengeId, PointReason.BET_TRANSFER, t.amount, at, counterpartyUserId = payer)) {
                "정산 흐름(받는 쪽) 실패 — 사용자 행이 없다 (userId=$receiver, challengeId=$challengeId)"
            }
            check(pointRepository.debitTransferPayer(payer, challengeId, receiver, t.amount, at)) {
                "정산 흐름(낸 쪽) 실패 — 새 음수 금지 조건이 깨졌거나 사용자 행이 없다 (userId=$payer, challengeId=$challengeId)"
            }
        }
        // 3. B < 0 — 묶임 해제를 흐름 뒤에.
        negative.forEach { release(it, challengeId, bet.amount, at) }

        val payoutByUser: Map<Long, Long> = userIds.zip(result.payouts).toMap()
        log.info(
            "포인트 정산: challengeId={}, pot={}, payouts={}, transfers={}, 판정 전 음수 잔액={}",
            challengeId, result.pot, payoutByUser,
            result.transfers.map { "${userIds[it.payerIndex]}→${userIds[it.receiverIndex]}:${it.amount}" },
            negative,
        )

        return completed.copy(
            participants = completed.participants.map { p -> payoutByUser[p.userId]?.let { p.copy(payout = it) } ?: p },
        )
    }

    private fun release(userId: Long, challengeId: Long, amount: Long, at: LocalDateTime) {
        check(pointRepository.change(userId, challengeId, PointReason.BET_RELEASE, amount, at)) {
            "정산 해제 실패 — 사용자 행이 없다 (userId=$userId, challengeId=$challengeId)"
        }
    }

    /**
     * L19 판정 무실패의 근거 — 사람마다 이 판의 순변화(`+betPoint − Σ냄 + Σ받음`)가 0 이상인가. [PointSettlement.distribute] 가
     * 이미 "낸 사람 흐름 합 = betPoint" 를 보장하지만, [settle] 의 쓰기 순서가 이 성질에 기대므로 여기서 한 번 더 못박는다.
     */
    private fun checkNetNonNegative(result: PointSettlement.Result, userIds: List<Long>, betPoint: Long, challengeId: Long) {
        userIds.indices.forEach { i ->
            val net = betPoint +
                result.transfers.filter { it.receiverIndex == i }.sumOf { it.amount } -
                result.transfers.filter { it.payerIndex == i }.sumOf { it.amount }
            check(net >= 0) { "정산 순변화가 음수 — 판 종료로 잔액이 내려간다 (challengeId=$challengeId, userId=${userIds[i]}, net=$net)" }
        }
    }

    /**
     * 신규 가입 지급 (point-ledger L2) — `SIGNUP_GRANT` [PointPolicy.SIGNUP_GRANT_AMOUNT](100,000).
     *
     * 가입 트랜잭션에서 `users` INSERT 직후에 부른다. 지급도 "조건부 UPDATE + 원장 1행" 한 경로를 타서
     * `points = Σ원장` 이 구조로 성립한다(계획 D2).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun grantSignup(userId: Long, at: LocalDateTime) {
        check(pointRepository.change(userId, null, PointReason.SIGNUP_GRANT, PointPolicy.SIGNUP_GRANT_AMOUNT, at)) {
            "가입 지급 실패 — 사용자 행이 없다 (userId=$userId)"
        }
    }

    /**
     * 탈퇴로 받을 돈 포기 (point-ledger L12, 계약 §5.2) — 친구마다 `FORFEIT` 두 줄: 탈퇴자 −m / 상대 +m (상대방 서로).
     * 상대의 빚이 장부에서 지워지고, 상대 잔액도 L10 과 같은 뜻으로 원래대로 돌아온다.
     *
     * 호출부(탈퇴)가 두 사람 행을 이미 잠갔다 — 여기 순서는 잠금에 영향이 없지만 friendId 오름차순으로 쓴다.
     * 탈퇴자 −m 은 잔액 조건에 걸리지 않는다: 탈퇴 가능 조건(줄 돈 0 · 묶인 판돈 0)이면 잔액 = 100,000 + Σ받을 돈 ≥ m (L3).
     * L19(SETTLE 로 음수)에서도 그대로다 — SETTLE 은 장부와 잔액을 같이 움직여 L3 식이 유지되고, 줄 돈 0 · 묶인 판돈 0 이면
     * 잔액 ≥ 100,000 > 0 이다. 그래서 FORFEIT 차감은 조건부 [PointRepository.change] 로 충분하다(음수가 될 수 없다).
     * 원장 유니크 `uq_point_ledger_forfeit`(user, counterparty) 가 이중 포기를 막는다.
     *
     * @param receivables 상대 id → 받을 돈(양수)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun forfeitReceivables(userId: Long, receivables: Map<Long, Long>, at: LocalDateTime) {
        receivables.toSortedMap().forEach { (friendId, m) ->
            require(m > 0) { "포기할 받을 돈은 양수: $m (userId=$userId, friendId=$friendId)" }
            check(pointRepository.change(userId, null, PointReason.FORFEIT, -m, at, counterpartyUserId = friendId)) {
                "받을 돈 포기(탈퇴자 −m) 실패 — 잔액 부족 또는 사용자 행 없음 (userId=$userId, friendId=$friendId, m=$m)"
            }
            check(pointRepository.change(friendId, null, PointReason.FORFEIT, m, at, counterpartyUserId = userId)) {
                "받을 돈 포기(상대 +m) 실패 — 사용자 행 없음 (userId=$friendId)"
            }
        }
        if (receivables.isNotEmpty()) log.info("받을 돈 포기(탈퇴): userId={}, {}", userId, receivables)
    }

    private data class Refund(val userId: Long, val challengeId: Long, val amount: Long)
}
