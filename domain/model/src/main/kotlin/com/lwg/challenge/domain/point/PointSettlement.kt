package com.lwg.challenge.domain.point

import com.lwg.challenge.domain.challenge.Outcome

/**
 * 판 종료 정산 규칙 (point-ledger spec L4·L5 — point-bet P8·P9 개정).
 *
 * ## 🔴 이 프로젝트에서 분배 계산이 존재하는 **유일한 곳**이다
 *
 * 입력은 판정값([Outcome])·기권 여부·1인당 금액뿐이다. 누가 받는지는 아래 L4 세 줄로만 정한다 — 인증 여부를
 * 다시 보지 않는다(판정 규칙은 `ChallengeVerdict.decideAll` 에만 있다). 그래서 *"같은 판정 → 같은 분배"* 가
 * 구조로 성립한다. 기권 여부는 판정을 다시 하려는 게 아니라 L4 의 "받는 사람이 없을 때" 대체 집합을 고르는 데만 쓴다.
 *
 * ## 소멸이 없다
 *
 * 포인트 = 친구 간 돈 장부(L1)다. 낸 돈은 반드시 누군가 받는다 — 모든 입력에서 `Σ transfers(낸 쪽) = Σ transfers(받은 쪽)`,
 * `Σ payouts = pot`.
 */
object PointSettlement {

    /** 서명자 1명의 정산 입력 — 판정값과 기권 여부. */
    data class Stake(val outcome: Outcome, val forfeited: Boolean)

    /**
     * 쌍별 흐름 1건 — 입력 목록 인덱스 기준. [amount] ≥ 1 (0 인 흐름은 만들지 않는다 — 원장 금액 0 금지).
     * @property payerIndex 낸 사람(받지 않는 사람)
     * @property receiverIndex 받는 사람
     */
    data class Transfer(val payerIndex: Int, val receiverIndex: Int, val amount: Long)

    /**
     * 정산 결과.
     * @property pot 판돈 = betPoint × 서명자 수
     * @property receiverIndices 받는 사람(L4), 문서 순서
     * @property transfers 쌍별 흐름. 순서 = 낸 사람 문서 순서 → 받는 사람 문서 순서
     * @property payouts 입력과 **같은 순서**의 "판 종료로 잔액에 돌아온 포인트"(계약 §6) =
     *   자기 몫(받는 사람만) + 받은 흐름 − 낸 흐름. 받지 않는 사람은 0.
     *
     * 불변식: `payouts.sum() == pot`, 낸 사람마다 낸 흐름 합 = betPoint, 흐름 전체 합(받은 + 낸) = 0.
     */
    data class Result(
        val pot: Long,
        val receiverIndices: List<Int>,
        val transfers: List<Transfer>,
        val payouts: List<Long>,
    )

    /**
     * - **L4 받는 사람**: `outcome ∈ {WIN, DRAW}` 인 사람. 없으면 **기권하지 않은 사람 전원**.
     *   🟡 그마저 없으면(전원 기권) **전원** — 낸 사람이 없으니 흐름 0, 각자 자기 몫을 돌려받는다.
     *   실제 판에서는 도달하지 않는다(남은 사람이 1명이 되는 기권이 그 자리에서 판을 끝낸다 — `decideAll` KDoc 0행).
     *   소멸 없음(L4)을 모든 입력에서 지키려고 정의만 해 둔다.
     * - **L5 나누는 단위**: 받지 않는 사람 1명의 몫(betPoint)씩 받는 사람 수 k 로 나눈다 —
     *   각 받는 사람 `floor(betPoint ÷ k)`, 나머지(`betPoint mod k`)는 받는 사람 중 **문서 순서 첫 사람**.
     *   받는 사람의 몫은 본인에게 그대로(흐름 없음).
     *
     * @param stakes SIGNED 참가자, 문서 순서(신청자 → 초대 순). 2명 이상.
     * @param betPoint 1인당 금액(≥1)
     * @throws IllegalArgumentException 2명 미만 또는 betPoint < 1
     * @throws ArithmeticException 판돈이 Long 범위를 넘을 때
     */
    fun distribute(stakes: List<Stake>, betPoint: Long): Result {
        require(stakes.size >= 2) { "정산 대상(서명자)은 2명 이상이다: ${stakes.size}" }
        require(betPoint >= 1) { "betPoint 는 1 이상: $betPoint" }
        val pot = Math.multiplyExact(betPoint, stakes.size.toLong())

        val receivers = receiversOf(stakes)
        val receiverSet = receivers.toSet()
        val k = receivers.size.toLong()
        val share = betPoint / k
        val rem = betPoint % k

        val transfers = stakes.indices.filterNot { it in receiverSet }.flatMap { payer ->
            receivers.mapIndexedNotNull { order, receiver ->
                val amount = if (order == 0) share + rem else share
                if (amount > 0) Transfer(payerIndex = payer, receiverIndex = receiver, amount = amount) else null
            }
        }

        val payouts = stakes.indices.map { i ->
            if (i in receiverSet) betPoint + transfers.filter { it.receiverIndex == i }.sumOf { it.amount } else 0L
        }

        val result = Result(pot = pot, receiverIndices = receivers, transfers = transfers, payouts = payouts)
        check(payouts.sum() == pot) { "정산 불변식 위반(Σpayout ≠ pot): $result" }
        check(
            stakes.indices.filterNot { it in receiverSet }
                .all { p -> transfers.filter { it.payerIndex == p }.sumOf { it.amount } == betPoint },
        ) { "정산 불변식 위반(낸 사람 흐름 합 ≠ betPoint): $result" }
        return result
    }

    private fun receiversOf(stakes: List<Stake>): List<Int> {
        val winners = stakes.indices.filter { stakes[it].outcome == Outcome.WIN || stakes[it].outcome == Outcome.DRAW }
        if (winners.isNotEmpty()) return winners
        val notForfeited = stakes.indices.filterNot { stakes[it].forfeited }
        if (notForfeited.isNotEmpty()) return notForfeited
        return stakes.indices.toList()
    }
}
