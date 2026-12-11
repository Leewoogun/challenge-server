package com.lwg.challenge.domain.challenge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.time.LocalDateTime

/** [Bet] 불변식과 [Challenge.pot]·TEXT 정산 값 금지 (point-bet). */
class BetTest {

    private val at = LocalDateTime.of(2026, 12, 1, 0, 0)

    private fun participant(userId: Long, role: ParticipantRole, signed: Boolean, payout: Long? = null) = Participant(
        userId = userId,
        role = role,
        mission = if (signed) "m" else null,
        signatureData = if (signed) "s" else null,
        signedAt = if (signed) at else null,
        rejected = false,
        outcome = null,
        forfeited = false,
        payout = payout,
    )

    private fun challenge(bet: Bet, participants: List<Participant>, burnedPoint: Long? = null) = Challenge(
        id = 1L,
        participants = participants,
        bet = bet,
        challengeDate = LocalDate.of(2026, 12, 2),
        deadline = at.plusDays(2),
        status = ChallengeStatus.PENDING,
        createdAt = at,
        completedAt = null,
        burnedPoint = burnedPoint,
    )

    @Test
    fun `Bet - Point 는 1 이상, Text 는 비어 있지 않다`() {
        assertThrows<IllegalArgumentException> { Bet.Point(0) }
        assertThrows<IllegalArgumentException> { Bet.Text(" ") }
        assertEquals(BetType.POINT, Bet.Point(1).type)
        assertEquals(BetType.TEXT, Bet.Text("커피").type)
    }

    @Test
    fun `pot - 서명 수 x betPoint, TEXT 면 null`() {
        val ps = listOf(
            participant(1L, ParticipantRole.CHALLENGER, signed = true),
            participant(2L, ParticipantRole.OPPONENT, signed = true),
            participant(3L, ParticipantRole.OPPONENT, signed = false),
        )
        assertEquals(2000L, challenge(Bet.Point(1000), ps).pot)
        assertNull(challenge(Bet.Text("커피"), ps).pot)
    }

    @Test
    fun `TEXT 인데 payout 이나 burnedPoint 가 있으면 생성 실패`() {
        val signed = listOf(
            participant(1L, ParticipantRole.CHALLENGER, signed = true),
            participant(2L, ParticipantRole.OPPONENT, signed = true, payout = 0),
        )
        assertThrows<IllegalArgumentException> { challenge(Bet.Text("커피"), signed) }
        val plain = listOf(
            participant(1L, ParticipantRole.CHALLENGER, signed = true),
            participant(2L, ParticipantRole.OPPONENT, signed = true),
        )
        assertThrows<IllegalArgumentException> { challenge(Bet.Text("커피"), plain, burnedPoint = 0) }
    }
}
