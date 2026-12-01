package com.lwg.challenge.domain.contract

import java.time.LocalDateTime

/**
 * 영혼의 맹세(계약서) 도메인 모델 (soul-oath). **본문과 완결 여부만** 든다.
 *
 * 서명은 참가자의 것이다 — `Participant.signatureData`/`signedAt` (V15 `challenge_participants`).
 * ①까지는 이 모델이 서명 4필드를 N=2 투영으로 들었고, ②에서 참가자로 옮겼다. 그래서 서명을 쓰는 저장소는
 * `ChallengeRepository` 하나다(두 저장소가 같은 행의 다른 컬럼을 나눠 쓰던 구조를 없앴다).
 *
 * `challenge_id` 에 UNIQUE 가 걸려 있어 **챌린지당 계약서는 최대 1건**이다.
 *
 * ## 생명주기
 * ```
 * 챌린지 생성        → row 생성, isFinalized=false (신청자 서명은 참가자 행에)
 * 응답(수락·거절)    → 본문 재렌더 (서명한 미션이 채워지고 빠진 사람이 지워진다)
 * 시작               → 최종 렌더, isFinalized=true → 챌린지가 IN_PROGRESS 로
 * ```
 *
 * 시간 필드는 KST (ADR-0010).
 */
data class Contract(
    val id: Long?,
    val challengeId: Long,
    val content: String,
    /** 시작 = 계약 완결. true 가 된 시점에만 챌린지가 IN_PROGRESS 로 전환된다. 이후 본문은 다시 렌더하지 않는다. */
    val isFinalized: Boolean,
    val createdAt: LocalDateTime,
)
