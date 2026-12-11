package com.lwg.challenge.domain.challenge

import com.lwg.challenge.core.challenge.KstDeadlineCalculator
import java.time.LocalDateTime

/**
 * 시작 전(`PENDING`) 챌린지의 **응답 규칙** — 수락·거절·지금 시작 뒤 무엇이 되는가 (결정 G3·G9·G23①, 계약 §0.5).
 *
 * ## 🔴 이 규칙이 존재하는 유일한 곳이다
 *
 * 수락·거절·"지금 시작" 세 경로가 전부 [settle] 을 부르고, 상세·시작 대기 목록의 `canStartNow` 가 전부
 * [canStartNow] 를 부른다. 앱에는 사본이 없다(계약 §0.4) — 여기서 조건이 갈리면 *"버튼은 보이는데 누르면
 * 거부"* 가 된다.
 *
 * Spring 도 DB 도 모르는 순수 함수다([ChallengeVerdict] 와 같은 선택).
 */
object ChallengeResponses {

    /** G23① — "수락자 2명 이상" 은 신청자를 포함한 서명 수다(G3 최소 2명과 같은 셈). */
    const val MIN_SIGNED_TO_START = 2

    /**
     * 응답 하나가 반영된 뒤의 상태.
     *
     * 거절 규칙은 항상 "남은 사람끼리 진행(최소 2명)" 이다 (G29 — 규칙 선택지 `rejectRule` 폐기).
     *
     * ```
     * WAITING 0명 + SIGNED ≥ 2      → IN_PROGRESS (마지막 응답이 수락이든 거절이든)
     * WAITING 0명 + SIGNED < 2      → REJECTED (신청자 빼고 전원 거절 — 파기는 이때뿐)
     * 그 외                         → PENDING
     * ```
     *
     * 🔑 **2명(1:1)에서는 현행과 같다** — 수락 = 시작, 거절 = `REJECTED`. 3명 이상에서 누가 거절해도 `WAITING` 이
     * 남아 있는 한 파기하지 않는다 — 신청자(항상 서명) + 대기 1명 이상이면 아직 2명이 될 수 있다.
     */
    fun settle(challenge: Challenge): ChallengeStatus {
        if (challenge.participants.any { it.response == ParticipantResponse.WAITING }) return ChallengeStatus.PENDING
        return if (challenge.signed.size >= MIN_SIGNED_TO_START) ChallengeStatus.IN_PROGRESS else ChallengeStatus.REJECTED
    }

    /**
     * "지금 시작" 을 [viewerId] 가 지금 누를 수 있는가 (G9 + G23①, G29 로 규칙 항목 삭제).
     *
     * 신청자 ∧ `PENDING` ∧ 마감 전 ∧ 서명 ≥ 2 ∧ 대기 ≥ 1. 대기가 0이면 이미 [settle] 이 시작했다.
     *
     * @param now KST. 마감 경계는 수락·거절과 같은 [KstDeadlineCalculator.isExpired] — `deadline` 정각은 아직 유효.
     */
    fun canStartNow(challenge: Challenge, viewerId: Long, now: LocalDateTime): Boolean =
        challenge.challengerId == viewerId &&
            challenge.status == ChallengeStatus.PENDING &&
            !KstDeadlineCalculator.isExpired(challenge.deadline, now) &&
            challenge.signed.size >= MIN_SIGNED_TO_START &&
            challenge.participants.any { it.response == ParticipantResponse.WAITING }
}
