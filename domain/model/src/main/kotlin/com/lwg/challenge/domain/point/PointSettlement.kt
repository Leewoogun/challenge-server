package com.lwg.challenge.domain.point

import com.lwg.challenge.domain.challenge.Outcome

/**
 * 포인트 정산 규칙 (spec P8·P9, 계약 §6).
 *
 * ## 🔴 이 프로젝트에서 분배 계산이 존재하는 **유일한 곳**이다
 *
 * 입력은 판정값([Outcome]) 목록과 1인당 금액뿐이다. 누가 받는지는 `outcome ∈ {WIN, DRAW}` 한 줄로만 정한다 —
 * 인증·기권 여부를 다시 보지 않는다(판정 규칙은 `ChallengeVerdict.decideAll` 에만 있다). 그래서
 * *"같은 판정 → 같은 분배"* 가 구조로 성립한다.
 */
object PointSettlement {

    /**
     * 정산 결과.
     * @property pot 판돈 = betPoint × 서명자 수
     * @property payouts 입력 outcomes 와 **같은 순서**의 지급액(0 포함)
     * @property burned 소멸액 — 받는 사람이 없으면 [pot], 있으면 0
     *
     * 불변식: `payouts.sum() + burned == pot`
     */
    data class Result(val pot: Long, val payouts: List<Long>, val burned: Long)

    /**
     * - P8: 판돈을 `WIN`/`DRAW` 인 사람 수로 나눠 지급. 그런 사람이 없으면 전부 소멸.
     * - P9: 각자 `floor(pot ÷ k)`, 나머지는 받는 사람 중 **문서 순서 첫 사람**이 전부.
     *
     * @param outcomes SIGNED 참가자의 판정값, 문서 순서(신청자 → 초대 순). 비어 있을 수 없다.
     * @param betPoint 1인당 금액(≥1)
     * @throws IllegalArgumentException 빈 목록 또는 betPoint < 1
     * @throws ArithmeticException 판돈이 Long 범위를 넘을 때
     */
    fun distribute(outcomes: List<Outcome>, betPoint: Long): Result {
        require(outcomes.isNotEmpty()) { "정산 대상(서명자)이 없다" }
        require(betPoint >= 1) { "betPoint 는 1 이상: $betPoint" }
        val pot = Math.multiplyExact(betPoint, outcomes.size.toLong())

        val receivers = outcomes.indices.filter { outcomes[it] == Outcome.WIN || outcomes[it] == Outcome.DRAW }
        val result = if (receivers.isEmpty()) {
            Result(pot = pot, payouts = List(outcomes.size) { 0L }, burned = pot)
        } else {
            val k = receivers.size.toLong()
            val share = pot / k
            val rem = pot % k
            val first = receivers.first()
            val receiverSet = receivers.toSet()
            val payouts = outcomes.indices.map { i ->
                when {
                    i == first -> share + rem
                    i in receiverSet -> share
                    else -> 0L
                }
            }
            Result(pot = pot, payouts = payouts, burned = 0L)
        }
        check(result.payouts.sum() + result.burned == pot) { "정산 불변식 위반: $result" }
        return result
    }
}
