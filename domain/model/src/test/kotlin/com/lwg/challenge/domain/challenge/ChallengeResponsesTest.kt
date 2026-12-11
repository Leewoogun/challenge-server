package com.lwg.challenge.domain.challenge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * [ChallengeResponses] — 응답 뒤 상태(계약 §0.5)와 "지금 시작" 가능 여부(G9·G23①)의 유일한 출처.
 *
 * [ChallengeResponses.settle] 은 **N=2·3·5 × 초대받은 사람 응답 3상태 전 조합**을 계약 §0.5 의 표(G29 — 거절 규칙
 * 고정 "남은 사람끼리")를 위에서부터 읽은 [specSettle] 과 대조한다. 1:1 은 그 표의 N=2 칸이 *"수락 = 시작, 거절 = 파기"*
 * 인지 따로 못박는다.
 */
class ChallengeResponsesTest {

    private val deadline = LocalDateTime.of(2026, 11, 21, 0, 0)
    private val beforeDeadline = deadline.minusHours(1)

    private fun participant(userId: Long, role: ParticipantRole, response: ParticipantResponse) = Participant(
        userId = userId,
        role = role,
        mission = if (response == ParticipantResponse.SIGNED || role == ParticipantRole.CHALLENGER) "m" else null,
        signatureData = if (response == ParticipantResponse.SIGNED) "s" else null,
        signedAt = if (response == ParticipantResponse.SIGNED) deadline.minusDays(1) else null,
        rejected = response == ParticipantResponse.REJECTED,
        outcome = null,
        forfeited = false,
    )

    /** 신청자(1L, 항상 서명) + 초대받은 사람들(2L..). */
    private fun challenge(invitees: List<ParticipantResponse>) = Challenge(
        id = 1L,
        participants = listOf(participant(1L, ParticipantRole.CHALLENGER, ParticipantResponse.SIGNED)) +
            invitees.mapIndexed { i, r -> participant(2L + i, ParticipantRole.OPPONENT, r) },
        bet = Bet.Text("b"),
        challengeDate = LocalDate.of(2026, 11, 20),
        deadline = deadline,
        status = ChallengeStatus.PENDING,
        createdAt = deadline.minusDays(2),
        completedAt = null,
    )

    /** 계약 §0.5 의 표를 위에서부터 읽은 순서 그대로. */
    private fun specSettle(invitees: List<ParticipantResponse>): ChallengeStatus {
        if (ParticipantResponse.WAITING in invitees) return ChallengeStatus.PENDING
        val signed = 1 + invitees.count { it == ParticipantResponse.SIGNED }
        return if (signed >= 2) ChallengeStatus.IN_PROGRESS else ChallengeStatus.REJECTED
    }

    private fun combos(n: Int): List<List<ParticipantResponse>> =
        (1..n).fold(listOf(emptyList())) { acc, _ -> acc.flatMap { p -> ParticipantResponse.entries.map { p + it } } }

    @Test
    fun `settle - N=2·3·5 전 조합이 계약 표와 같다`() {
        var cells = 0
        for (inviteeCount in listOf(1, 2, 4)) {
            combos(inviteeCount).forEach { invitees ->
                assertEquals(specSettle(invitees), ChallengeResponses.settle(challenge(invitees)), "$invitees")
                cells++
            }
        }
        assertEquals(3 + 9 + 81, cells)
    }

    @Test
    fun `settle - 1대1 은 수락이면 시작 거절이면 파기 대기면 그대로다`() {
        assertEquals(ChallengeStatus.IN_PROGRESS, ChallengeResponses.settle(challenge(listOf(ParticipantResponse.SIGNED))))
        assertEquals(ChallengeStatus.REJECTED, ChallengeResponses.settle(challenge(listOf(ParticipantResponse.REJECTED))))
        assertEquals(ChallengeStatus.PENDING, ChallengeResponses.settle(challenge(listOf(ParticipantResponse.WAITING))))
    }

    @Test
    fun `settle - G29 3명 이상에서 거절이 있어도 대기자가 남아 있으면 파기하지 않는다`() {
        assertEquals(
            ChallengeStatus.PENDING,
            ChallengeResponses.settle(challenge(listOf(ParticipantResponse.REJECTED, ParticipantResponse.WAITING))),
        )
        assertEquals(
            ChallengeStatus.PENDING,
            ChallengeResponses.settle(
                challenge(listOf(ParticipantResponse.REJECTED, ParticipantResponse.SIGNED, ParticipantResponse.WAITING, ParticipantResponse.WAITING)),
            ),
        )
    }

    @Test
    fun `settle - G29 파기는 대기 0명이고 서명이 2명 미만일 때뿐이다`() {
        assertEquals(
            ChallengeStatus.REJECTED,
            ChallengeResponses.settle(challenge(listOf(ParticipantResponse.REJECTED, ParticipantResponse.REJECTED))),
        )
    }

    @Test
    fun `settle - 거절이 마지막 응답이어도 서명 2명 이상이면 시작한다`() {
        assertEquals(
            ChallengeStatus.IN_PROGRESS,
            ChallengeResponses.settle(challenge(listOf(ParticipantResponse.SIGNED, ParticipantResponse.REJECTED))),
        )
    }

    // ─── canStartNow ─────────────────────────────────────────────

    private val ready = challenge(listOf(ParticipantResponse.SIGNED, ParticipantResponse.WAITING))

    @Test
    fun `canStartNow - 신청자 PENDING 마감 전 서명 2명 대기 1명이면 참이다`() {
        assertTrue(ChallengeResponses.canStartNow(ready, viewerId = 1L, now = beforeDeadline))
    }

    @Test
    fun `canStartNow - 조건 하나만 빠져도 거짓이다`() {
        assertFalse(ChallengeResponses.canStartNow(ready, viewerId = 2L, now = beforeDeadline), "신청자가 아니다")
        assertFalse(ChallengeResponses.canStartNow(ready.copy(status = ChallengeStatus.IN_PROGRESS), 1L, beforeDeadline), "PENDING 아님")
        assertFalse(ChallengeResponses.canStartNow(ready, 1L, deadline.plusSeconds(1)), "마감 경과")
        assertFalse(
            ChallengeResponses.canStartNow(challenge(listOf(ParticipantResponse.WAITING, ParticipantResponse.WAITING)), 1L, beforeDeadline),
            "G23① 서명은 신청자 포함 2명이 최소다",
        )
        assertFalse(
            ChallengeResponses.canStartNow(challenge(listOf(ParticipantResponse.SIGNED, ParticipantResponse.REJECTED)), 1L, beforeDeadline),
            "대기자가 없다",
        )
    }

    @Test
    fun `canStartNow - G29 거절한 사람이 있어도 서명 2명 대기 1명이면 참이다 (규칙 항목 없음)`() {
        val withRejected = challenge(listOf(ParticipantResponse.SIGNED, ParticipantResponse.REJECTED, ParticipantResponse.WAITING))
        assertTrue(ChallengeResponses.canStartNow(withRejected, 1L, beforeDeadline))
    }

    @Test
    fun `canStartNow - 마감 정각은 아직 유효하다 (수락과 같은 경계)`() {
        assertTrue(ChallengeResponses.canStartNow(ready, 1L, deadline))
    }
}
