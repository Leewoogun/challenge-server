package com.lwg.challenge.domain.challenge

import com.lwg.challenge.domain.challenge.ChallengeVerdict.Standing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * [ChallengeVerdict.decideAll] 단위 테스트 (group-challenge-schema).
 *
 * 🔴 이 파일의 핵심은 [N=2 는 일반화 이전 규칙표와 12칸 전부 같은 값이다] 다. 기대값 표는
 * 일반화 **이전** `decide` 의 `when` 을 그대로 옮겨 적은 것이라, `decideAll` 이 그 표에서
 * 한 칸이라도 벗어나면 여기서 깨진다 — `decide` 가 이제 `decideAll` 을 타므로
 * [ChallengeVerdictTest] 만으로는 "둘이 같은 규칙을 공유한다" 까지밖에 증명하지 못한다.
 *
 * ⚠️ "기권자가 있고 남은 사람이 2명 이상" 칸은 ②의 미확정 칸이라 **일부러 고정하지 않는다**
 * ([ChallengeVerdict.decideAll] KDoc).
 */
class ChallengeVerdictParticipantsTest {

    /** 일반화 이전 `decide` 의 규칙표 — (challengerVerified, opponentVerified, forfeit) → result. */
    private val legacyTable: List<Triple<Pair<Boolean, Boolean>, Forfeit?, ChallengeResult>> = buildList {
        for (c in listOf(true, false)) {
            for (o in listOf(true, false)) {
                add(Triple(c to o, Forfeit.CHALLENGER, ChallengeResult.OPPONENT_WIN))
                add(Triple(c to o, Forfeit.OPPONENT, ChallengeResult.CHALLENGER_WIN))
                val noForfeit = when {
                    c && o -> ChallengeResult.DRAW
                    c -> ChallengeResult.CHALLENGER_WIN
                    o -> ChallengeResult.OPPONENT_WIN
                    else -> ChallengeResult.BOTH_LOSE
                }
                add(Triple(c to o, null, noForfeit))
            }
        }
    }

    @Test
    fun `N=2 는 일반화 이전 규칙표 12칸과 양쪽 관점 모두 같은 값이다`() {
        assertEquals(12, legacyTable.size)
        legacyTable.forEach { (verified, forfeit, expected) ->
            val (c, o) = verified
            val outcomes = ChallengeVerdict.decideAll(
                listOf(
                    Standing(verified = c, forfeited = forfeit == Forfeit.CHALLENGER),
                    Standing(verified = o, forfeited = forfeit == Forfeit.OPPONENT),
                ),
            )
            val case = "challenger=$c opponent=$o forfeit=$forfeit"
            assertEquals(ChallengeVerdict.outcomeFor(expected, isChallenger = true), outcomes[0], case)
            assertEquals(ChallengeVerdict.outcomeFor(expected, isChallenger = false), outcomes[1], case)
            assertEquals(expected, ChallengeVerdict.decide(c, o, forfeit), case)
        }
    }

    @Test
    fun `resultOf 는 challenger 관점 outcomeFor 의 역함수다`() {
        ChallengeResult.entries.forEach { result ->
            assertEquals(result, ChallengeVerdict.resultOf(ChallengeVerdict.outcomeFor(result, isChallenger = true)))
        }
    }

    // ─── N=3 — 결정 G1 / G4 의 확정 칸만 ─────────────────────────

    @Test
    fun `G1 - 인증한 사람 전원 승, 못 한 사람 패`() {
        assertEquals(
            listOf(Outcome.WIN, Outcome.WIN, Outcome.LOSE),
            ChallengeVerdict.decideAll(
                listOf(Standing(true, false), Standing(true, false), Standing(false, false)),
            ),
        )
    }

    @Test
    fun `G1 - 전원 인증은 무승부, 전원 미인증은 전원 패`() {
        assertEquals(
            List(3) { Outcome.DRAW },
            ChallengeVerdict.decideAll(List(3) { Standing(verified = true, forfeited = false) }),
        )
        assertEquals(
            List(3) { Outcome.BOTH_LOSE },
            ChallengeVerdict.decideAll(List(3) { Standing(verified = false, forfeited = false) }),
        )
    }

    @Test
    fun `G4 - 기권으로 남은 사람이 1명이면 인증과 무관하게 그 사람이 이긴다`() {
        assertEquals(
            listOf(Outcome.LOSE, Outcome.LOSE, Outcome.WIN),
            ChallengeVerdict.decideAll(
                listOf(Standing(false, true), Standing(true, true), Standing(false, false)),
            ),
        )
    }
}
