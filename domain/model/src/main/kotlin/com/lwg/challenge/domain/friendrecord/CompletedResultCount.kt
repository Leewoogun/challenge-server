package com.lwg.challenge.domain.friendrecord

import com.lwg.challenge.domain.challenge.ChallengeResult

/**
 * 두 사람 사이 `COMPLETED` 챌린지를 `(신청자, 역할 기준 결과)` 로 묶은 건수 한 줄 (friend-record T-B1).
 * V15 이후 역할 기준 결과는 저장되지 않고 신청자 참가자 행의 outcome 에서 되돌린다 (group-challenge-schema).
 *
 * ## 🔴 역할 기준 그대로 담는다 — 관점 환산을 하지 않는다
 *
 * 저장소는 `ChallengeResult`(역할 기준)와 **누가 challenger 였는지**만 돌려준다. 이걸 "내 승" /
 * "친구 승" 으로 바꾸는 것은 [com.lwg.challenge.domain.challenge.ChallengeVerdict.outcomeFor] 의 일이고,
 * 그 호출은 서비스에 있다. SQL 에서 `CASE` 로 승패를 세면 판정 환산 규칙의 두 번째 사본이 쿼리
 * 문자열 안에 생긴다.
 */
data class CompletedResultCount(
    val challengerId: Long,
    val result: ChallengeResult,
    val count: Int,
)
