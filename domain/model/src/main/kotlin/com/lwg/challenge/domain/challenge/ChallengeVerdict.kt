package com.lwg.challenge.domain.challenge

/**
 * 한 사람 관점의 결과. 홈·상세·보관함·친구 전적이 소비하고, 전적 집계
 * ([com.lwg.challenge.domain.userrecord.UserRecord])의 입력이다.
 *
 * ## 🔴 `BOTH_LOSE` 가 **4번째 값으로 들어와 있다** (모바일 협의로 확정)
 *
 * 앱이 "아무도 못 했다" 를 그리려고 인증 상태로 **역산**하면 판정 규칙의 두 번째 사본이 앱에 생긴다.
 * [BOTH_LOSE] 는 **관점 중립**이라 누가 봐도 뜻이 같다. N≥3 에서는 "전원 패배" 로 표시한다(G23③ — wire 값 유지).
 *
 * ⚠️ 이 enum 을 `when` 으로 소비하는 쪽은 **[BOTH_LOSE] 도 패배로 세야 한다** (`losses` / `current_loss_streak`).
 */
enum class Outcome { WIN, LOSE, DRAW, BOTH_LOSE }

/**
 * 챌린지 판정 규칙 (기획 §2.6, 결정 G1·G4·G16).
 *
 * ## 🔴 이 프로젝트에서 판정 규칙이 존재하는 **유일한 곳**이다
 *
 * 자정 배치·기권·친구 전적의 쌍 판정(G6)이 전부 [decideAll] 하나를 부른다. 규칙을 서비스 `when` 으로
 * 흩뿌리면 배치가 매긴 결과와 화면이 계산한 결과가 갈리고, 그건 컴파일러도 테스트도 잡지 못한다.
 *
 * ## "미인증" 의 정의는 호출부가 아니라 이 KDoc 이 정한다
 *
 * `VerificationStatus.VERIFIED` 가 **아닌 모든 것**이 미인증이다 — `PENDING`, `FAILED`, row 부재까지.
 * row 부재는 enum 으로 표현할 수 없으므로 환산은 호출부 책임이고, 이 함수는 [Standing] 만 본다.
 *
 * ## 역할 기준 결과가 사라졌다 (group-challenge ②)
 *
 * ①까지 있던 `ChallengeResult`(`CHALLENGER_WIN` 등)·`decide`·`outcomeFor`·`resultOf`·`Forfeit` 는 2명에서만
 * 뜻이 있는 어휘라 지웠다. 결과는 처음부터 참가자별로 저장된다(V15 `challenge_participants.outcome`).
 */
object ChallengeVerdict {

    /** 판정 입력 — 참가자 1명의 인증·기권 여부. */
    data class Standing(val verified: Boolean, val forfeited: Boolean)

    /**
     * 참가자 N명의 결과를 **각자 관점**으로 정한다. 순서대로 걸린다:
     *
     * 0. 🟡 **전원 기권** → 전원 [Outcome.BOTH_LOSE]. 실제 챌린지에서는 **도달하지 않는다** — 남은 사람이
     *    1명이 되는 기권이 그 자리에서 판을 끝내기 때문이다(아래 2행). 친구 전적의 **쌍 판정**(G6)에서만
     *    닿는다(그룹에서 두 사람이 다 기권한 경우). 이 행이 없으면 쌍이 [LOSE, LOSE] 가 되어 스코어 4칸
     *    어디에도 안 들어가고 *"스코어 합 == 목록 건수"* 불변식이 깨진다. (pm 확인 Q2 — 2026-11-18 송부)
     * 1. 기권자 → [Outcome.LOSE]
     * 2. 기권으로 **남은 사람이 1명** → 그 사람 [Outcome.WIN] — 인증 여부를 보지 않는다 (G4).
     *    1:1 의 *"기권 = 상대 즉시 승"* 이 정확히 이 행의 N=2 다.
     * 3. 남은 사람 **전원 인증** → [Outcome.DRAW] (G1, 기권자가 있어도 — G16)
     * 4. 남은 사람 **전원 미인증** → [Outcome.BOTH_LOSE] (G1 "전원 패", 기권자가 있어도 — G16)
     * 5. 그 외 — 인증한 사람 [Outcome.WIN], 못 한 사람 [Outcome.LOSE] (G1)
     *
     * 3·4행의 기권자 칸은 ①에서 미확정이었다가 **G16(2026-11-18 사용자 확정)** 으로 고정됐다 —
     * *"기권자를 빼고 G1 그대로"*. 별도 규칙이 생기지 않는 안이다.
     *
     * @return [participants] 와 **같은 순서**의 결과.
     */
    fun decideAll(participants: List<Standing>): List<Outcome> {
        require(participants.size >= 2) { "참가자는 2명 이상이다: ${participants.size}" }
        val remaining = participants.filterNot { it.forfeited }
        return participants.map { p ->
            when {
                remaining.isEmpty() -> Outcome.BOTH_LOSE
                p.forfeited -> Outcome.LOSE
                remaining.size == 1 -> Outcome.WIN
                remaining.all { it.verified } -> Outcome.DRAW
                remaining.none { it.verified } -> Outcome.BOTH_LOSE
                p.verified -> Outcome.WIN
                else -> Outcome.LOSE
            }
        }
    }
}
