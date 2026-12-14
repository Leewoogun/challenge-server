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
 * `userId` 오름차순으로 [PointRepository.change] 를 부른다 — 조건부 UPDATE 가 사용자 행 잠금을 그 순서로 잡아
 * 모든 다인 경로가 같은 순서가 된다(교착 없음).
 *
 * ## 분배 계산을 여기서 하지 않는다
 *
 * 누가 얼마를 받는지는 [PointSettlement.distribute] 가 정한다. 이 클래스는 그 결과를 원장과 모델에 옮길 뿐이다.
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
     * 호출부가 정한다(생성 700 / 수락 705, 문구 동일).
     *
     * @return 차감했으면 true, 잔액 부족(또는 사용자 행 없음)이면 false
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun lockStake(challengeId: Long, bet: Bet.Point, userId: Long, at: LocalDateTime): Boolean =
        pointRepository.change(userId, challengeId, PointReason.BET_LOCK, -bet.amount, at)

    /**
     * 사람마다 "현재 잔액 ≥ [amount]" 인지 (notification-landing N7 — §1 조회·§2 생성 검증 공통 판정).
     *
     * 경계는 수락 차감 조건(`points − amount ≥ 0`)과 같다 — 같으면 걸 수 있다. 사용자 행이 없으면 false.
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
     * 판정이 끝난 챌린지를 정산한다 (계약 §6, P8·P9). TEXT 면 [completed] 를 그대로 돌려준다.
     *
     * - 입력은 `SIGNED` 참가자의 `outcome`(문서 순서)과 betPoint 뿐 — 판정 규칙을 다시 보지 않는다.
     * - 지급액 > 0 인 사람만 `BET_PAYOUT` 원장(userId 오름차순).
     * - 반환값은 `SIGNED` 전원 `payout`(0 포함) + `burnedPoint` 가 채워진 **사본**이다. 저장은 호출부가 한다.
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
        val outcomes = signed.map { p ->
            checkNotNull(p.outcome) { "서명자 outcome 이 없다 (challengeId=$challengeId, userId=${p.userId})" }
        }
        val result = PointSettlement.distribute(outcomes, bet.amount)
        val payoutByUser: Map<Long, Long> = signed.map { it.userId }.zip(result.payouts).toMap()

        payoutByUser.filterValues { it > 0 }.toSortedMap().forEach { (userId, amount) ->
            check(pointRepository.change(userId, challengeId, PointReason.BET_PAYOUT, amount, at)) {
                "정산 지급 실패 — 사용자 행이 없다 (userId=$userId, challengeId=$challengeId)"
            }
        }
        log.info(
            "포인트 정산: challengeId={}, pot={}, payouts={}, burned={}",
            challengeId, result.pot, payoutByUser, result.burned,
        )

        return completed.copy(
            participants = completed.participants.map { p -> payoutByUser[p.userId]?.let { p.copy(payout = it) } ?: p },
            burnedPoint = result.burned,
        )
    }

    /**
     * 신규 가입 지급 (P1) — `SIGNUP_GRANT` 1,000,000.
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

    private data class Refund(val userId: Long, val challengeId: Long, val amount: Long)
}
