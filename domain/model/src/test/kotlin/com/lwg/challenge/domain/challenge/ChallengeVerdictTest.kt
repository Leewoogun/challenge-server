package com.lwg.challenge.domain.challenge

import com.lwg.challenge.domain.challenge.ChallengeVerdict.Standing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [ChallengeVerdict.decideAll] — 판정 규칙의 유일한 출처 (G1·G4·G16, group-challenge).
 *
 * 1. **N=2 12칸**(4 인증조합 × 기권 3상태)을 일반화 **이전** 1:1 규칙표 그대로 적어 대조한다 — ①의
 *    `ChallengeVerdictParticipantsTest` 가 하던 일을 이어받는다. 1:1 판정이 한 칸이라도 바뀌면 여기서 깨진다.
 * 2. **N=2·3·5 전 조합**(참가자마다 인증 / 미인증 / 기권 3상태 → 9 + 27 + 243칸)을 spec 문장으로 적은
 *    [specOutcome] 과 대조한다. 이 오라클은 구현을 따라 쓴 것이 아니라 결정표(spec G1·G4·G16)를 사람이 읽는
 *    순서대로 옮긴 것이다 — 구현이 `when` 순서를 바꿔 한 칸이 달라지면 깨진다.
 * 3. 결정 문장마다 예시 1건(사람이 읽는 증거).
 *
 * "기권자는 인증하지 않았다" — 인증한 사람은 기권할 수 없다(`ChallengeForfeitService`). 그래서 3상태다.
 */
class ChallengeVerdictTest {

    private enum class S(val standing: Standing) {
        VERIFIED(Standing(verified = true, forfeited = false)),
        UNVERIFIED(Standing(verified = false, forfeited = false)),
        FORFEITED(Standing(verified = false, forfeited = true)),
    }

    private fun decide(vararg s: S): List<Outcome> = ChallengeVerdict.decideAll(s.map { it.standing })

    // ─── 1. N=2 = 일반화 이전 1:1 규칙표 ─────────────────────────────

    /**
     * group-challenge 이전 `decide(challengerVerified, opponentVerified, forfeit)` 의 표 그대로 —
     * (신청자, 상대) → (신청자 결과, 상대 결과).
     */
    private val legacyPairTable: Map<Pair<S, S>, Pair<Outcome, Outcome>> = mapOf(
        (S.VERIFIED to S.VERIFIED) to (Outcome.DRAW to Outcome.DRAW),
        (S.VERIFIED to S.UNVERIFIED) to (Outcome.WIN to Outcome.LOSE),
        (S.UNVERIFIED to S.VERIFIED) to (Outcome.LOSE to Outcome.WIN),
        (S.UNVERIFIED to S.UNVERIFIED) to (Outcome.BOTH_LOSE to Outcome.BOTH_LOSE),
        // 🔴 기권이 가장 먼저 걸린다 — 상대의 인증 여부와 무관하게 상대가 이긴다 (challenge-forfeit 2026-09-05).
        (S.FORFEITED to S.VERIFIED) to (Outcome.LOSE to Outcome.WIN),
        (S.FORFEITED to S.UNVERIFIED) to (Outcome.LOSE to Outcome.WIN),
        (S.VERIFIED to S.FORFEITED) to (Outcome.WIN to Outcome.LOSE),
        (S.UNVERIFIED to S.FORFEITED) to (Outcome.WIN to Outcome.LOSE),
    )

    @Test
    fun `N=2 는 일반화 이전 1대1 규칙표와 같은 값이다`() {
        // 1:1 의 12칸 중 기권 칸 4칸은 "기권자가 인증한" 조합이라 위 3상태에서 빠진다 — 기권자는 인증할 수 없다.
        // 기권자 인증 여부를 일부러 켜도 결과가 같아야 한다(기권은 인증 상태보다 위에 선다).
        legacyPairTable.forEach { (input, expected) ->
            assertEquals(expected.toList(), decide(input.first, input.second), "입력 $input")
        }
        assertEquals(
            listOf(Outcome.LOSE, Outcome.WIN),
            ChallengeVerdict.decideAll(listOf(Standing(verified = true, forfeited = true), Standing(verified = false, forfeited = false))),
            "기권자의 인증 여부는 결과를 바꾸지 않는다",
        )
    }

    @Test
    fun `양측 인증은 무승부다`() = assertEquals(listOf(Outcome.DRAW, Outcome.DRAW), decide(S.VERIFIED, S.VERIFIED))

    @Test
    fun `양측 미인증은 양측 패다`() =
        assertEquals(listOf(Outcome.BOTH_LOSE, Outcome.BOTH_LOSE), decide(S.UNVERIFIED, S.UNVERIFIED))

    @Test
    fun `기권했는데 상대도 미인증이어도 상대가 이긴다`() =
        assertEquals(listOf(Outcome.LOSE, Outcome.WIN), decide(S.FORFEITED, S.UNVERIFIED))

    // ─── 2. N=2·3·5 전 조합 — spec 결정표 오라클 ──────────────────────

    /**
     * spec 문장을 **위에서부터 읽은 순서**로 옮긴 결정표. 구현([ChallengeVerdict.decideAll])을 보고 쓴 것이 아니다.
     *
     * - G4: 기권자 패배. 기권으로 남은 사람이 1명이면 그 사람 승.
     * - G16: 기권자가 있어도 남은 사람끼리 G1.
     * - G1: 전원 인증 = 무승부, 전원 미인증 = 전원 패, 그 외 인증 승·미인증 패.
     * - (Q2, pm 확인 중) 전원 기권 = 전원 BOTH_LOSE — 실제 챌린지에선 도달 불가, 친구 전적 쌍 판정 전용.
     */
    private fun specOutcome(all: List<S>, me: S): Outcome {
        val remaining = all.filter { it != S.FORFEITED }
        if (remaining.isEmpty()) return Outcome.BOTH_LOSE
        if (me == S.FORFEITED) return Outcome.LOSE
        if (remaining.size == 1) return Outcome.WIN
        if (remaining.all { it == S.VERIFIED }) return Outcome.DRAW
        if (remaining.none { it == S.VERIFIED }) return Outcome.BOTH_LOSE
        return if (me == S.VERIFIED) Outcome.WIN else Outcome.LOSE
    }

    private fun combinations(n: Int): List<List<S>> =
        (1..n).fold(listOf(emptyList())) { acc, _ -> acc.flatMap { prefix -> S.entries.map { prefix + it } } }

    @Test
    fun `N=2·3·5 전 조합이 결정표와 같다`() {
        var cells = 0
        for (n in listOf(2, 3, 5)) {
            combinations(n).forEach { combo ->
                val actual = ChallengeVerdict.decideAll(combo.map { it.standing })
                assertEquals(combo.map { specOutcome(combo, it) }, actual, "N=$n $combo")
                cells++
            }
        }
        assertEquals(9 + 27 + 243, cells, "조합 수가 줄었다면 열거가 빠진 것이다")
    }

    @Test
    fun `어떤 조합에서도 결과는 입력과 같은 순서 같은 길이다`() {
        combinations(5).forEach { combo ->
            assertEquals(5, ChallengeVerdict.decideAll(combo.map { it.standing }).size, "$combo")
        }
    }

    @Test
    fun `이긴 사람과 무승부가 한 판에 섞이지 않는다`() {
        // 내기 방향(G21 "진 사람들 → 이긴 사람들") 은 WIN 이 있을 때만 정의된다. DRAW 와 WIN 이 섞이면 화면이 거짓말을 한다.
        for (n in listOf(2, 3, 5)) {
            combinations(n).forEach { combo ->
                val out = ChallengeVerdict.decideAll(combo.map { it.standing }).toSet()
                assertTrue(!(Outcome.WIN in out && Outcome.DRAW in out), "N=$n $combo → $out")
                assertTrue(!(Outcome.WIN in out && Outcome.BOTH_LOSE in out), "N=$n $combo → $out")
            }
        }
    }

    // ─── 3. 결정 문장마다 예시 ───────────────────────────────────────

    @Test
    fun `G1 - 인증한 사람 전원 승, 못 한 사람 패`() =
        assertEquals(listOf(Outcome.WIN, Outcome.WIN, Outcome.LOSE), decide(S.VERIFIED, S.VERIFIED, S.UNVERIFIED))

    @Test
    fun `G1 - 전원 인증은 무승부, 전원 미인증은 전원 패`() {
        assertEquals(List(3) { Outcome.DRAW }, decide(S.VERIFIED, S.VERIFIED, S.VERIFIED))
        assertEquals(List(3) { Outcome.BOTH_LOSE }, decide(S.UNVERIFIED, S.UNVERIFIED, S.UNVERIFIED))
    }

    @Test
    fun `G4 - 기권으로 남은 사람이 1명이면 인증과 무관하게 그 사람이 이긴다`() =
        assertEquals(listOf(Outcome.LOSE, Outcome.LOSE, Outcome.WIN), decide(S.FORFEITED, S.FORFEITED, S.UNVERIFIED))

    @Test
    fun `G16 - 기권자를 빼고 남은 전원 인증이면 무승부, 기권자는 패`() =
        assertEquals(listOf(Outcome.LOSE, Outcome.DRAW, Outcome.DRAW), decide(S.FORFEITED, S.VERIFIED, S.VERIFIED))

    @Test
    fun `G16 - 기권자를 빼고 남은 전원 미인증이면 전원 패, 기권자는 패`() =
        assertEquals(listOf(Outcome.LOSE, Outcome.BOTH_LOSE, Outcome.BOTH_LOSE), decide(S.FORFEITED, S.UNVERIFIED, S.UNVERIFIED))

    @Test
    fun `G16 - 기권자가 있어도 남은 사람끼리 갈리면 인증 승 미인증 패`() =
        assertEquals(
            listOf(Outcome.WIN, Outcome.LOSE, Outcome.LOSE, Outcome.WIN, Outcome.LOSE),
            decide(S.VERIFIED, S.UNVERIFIED, S.FORFEITED, S.VERIFIED, S.FORFEITED),
        )

    @Test
    fun `전원 기권은 전원 BOTH_LOSE 다 — 친구 전적 쌍 판정 전용 칸`() =
        assertEquals(listOf(Outcome.BOTH_LOSE, Outcome.BOTH_LOSE), decide(S.FORFEITED, S.FORFEITED))
}
