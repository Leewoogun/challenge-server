package com.lwg.challenge.domain.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.challenge.Outcome

/**
 * 친구 전적의 **쌍 결과** (결정 G6) — 그룹 안의 두 사람을 1:1 로 판정한 것처럼 본 결과.
 *
 * 예: A·B 인증, C 미인증 → 그룹 결과는 A WIN·B WIN·C LOSE 지만 쌍으로는 A-B DRAW, A-C A WIN.
 * 그룹 결과(참가자 `outcome`)를 그대로 세면 A-B 가 둘 다 이긴 판이 되어 스코어가 거짓말을 한다.
 *
 * ## 🔴 규칙을 새로 쓰지 않는다 — 쌍을 [ChallengeVerdict.decideAll] 에 다시 태운다
 *
 * 입력은 두 사람의 인증 여부·기권 여부뿐이다(나머지 참가자는 보지 않는다).
 *
 * ## 2명 판은 다시 판정하지 않는다 — 저장된 `outcome` 이 곧 쌍 결과다
 *
 * 쌍 = 그룹이라 같은 함수·같은 입력이면 같은 값이지만, V15 이전에 판정된 행은 **인증 행이 판정 입력과
 * 같다는 보장이 없다**(계약서·인증 행이 없던 옛 데이터). 다시 계산하면 1:1 친구 전적이 조용히 바뀔 수
 * 있어, 판정 시점에 기록된 값을 그대로 쓴다.
 */
object PairOutcome {

    /**
     * @param verifiedUserIds 이 챌린지에서 인증(`VERIFIED`)한 사람. 미인증 정의는 [ChallengeVerdict] KDoc.
     * @return (내 쌍 결과, 친구 쌍 결과). 두 사람 다 `SIGNED` 인 `COMPLETED` 판이어야 한다.
     */
    fun of(challenge: Challenge, me: Long, friendId: Long, verifiedUserIds: Set<Long>): Pair<Outcome, Outcome> {
        val mine = checkNotNull(challenge.participantOf(me)) { "참가자가 아니다 (challengeId=${challenge.id}, userId=$me)" }
        val friends = checkNotNull(challenge.participantOf(friendId)) {
            "참가자가 아니다 (challengeId=${challenge.id}, userId=$friendId)"
        }
        if (challenge.signed.size == 2) {
            return requireOutcome(challenge, mine.outcome) to requireOutcome(challenge, friends.outcome)
        }
        val (myPair, friendPair) = ChallengeVerdict.decideAll(
            listOf(
                ChallengeVerdict.Standing(verified = me in verifiedUserIds, forfeited = mine.forfeited),
                ChallengeVerdict.Standing(verified = friendId in verifiedUserIds, forfeited = friends.forfeited),
            ),
        )
        return myPair to friendPair
    }

    private fun requireOutcome(challenge: Challenge, outcome: Outcome?): Outcome =
        outcome ?: error("COMPLETED 인 challenge 의 참가자 outcome 은 null 일 수 없습니다: id=${challenge.id}")
}
