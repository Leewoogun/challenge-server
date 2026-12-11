package com.lwg.challenge.domain.challenge

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 1:1 시드 — group-challenge 이전의 2인 모양 그대로 받아 **참가자 2명** [Challenge] 를 만든다 (테스트 전용).
 *
 * 기존 1:1 테스트의 시드·단언을 바꾸지 않고 N명 모델로 옮기기 위한 어댑터다. 응답 상태는 [status] 에서 정한다 —
 * 신청자는 항상 서명, 상대는 `IN_PROGRESS`/`COMPLETED` 면 서명 · `REJECTED` 면 거절 · 그 외 대기(1:1 에서 실제로
 * 그 밖의 조합은 생기지 않는다).
 *
 * @param result 역할로 적은 1:1 결과([PairResult]). 참가자별 outcome 으로 풀린다.
 * @param forfeitedBy 기권한 사람의 userId.
 * @param betContent TEXT 내기 문구 — [bet] 을 주지 않으면 `Bet.Text(betContent)` 가 된다(point-bet 이전 호출부 무변경).
 * @param bet 내기를 직접 지정(POINT 테스트용). 주면 [betContent] 는 무시된다.
 */
fun oneOnOne(
    id: Long?,
    challengerId: Long,
    opponentId: Long,
    challengerMission: String,
    opponentMission: String?,
    betContent: String,
    challengeDate: LocalDate,
    deadline: LocalDateTime,
    status: ChallengeStatus,
    result: PairResult?,
    createdAt: LocalDateTime,
    completedAt: LocalDateTime?,
    forfeitedBy: Long?,
    challengerSignature: String? = "{\"v\":1,\"g\":1000,\"s\":[[1,2,3,4]]}",
    opponentSignature: String? = "{\"v\":1,\"g\":1000,\"s\":[[5,6,7,8]]}",
    opponentSignedAt: LocalDateTime? = createdAt,
    bet: Bet? = null,
): Challenge {
    val opponentSigned = status == ChallengeStatus.IN_PROGRESS || status == ChallengeStatus.COMPLETED
    return Challenge(
        id = id,
        participants = listOf(
            Participant(
                userId = challengerId,
                role = ParticipantRole.CHALLENGER,
                mission = challengerMission,
                signatureData = challengerSignature,
                signedAt = createdAt,
                rejected = false,
                outcome = result?.challengerOutcome,
                forfeited = forfeitedBy == challengerId,
            ),
            Participant(
                userId = opponentId,
                role = ParticipantRole.OPPONENT,
                mission = opponentMission,
                signatureData = if (opponentSigned) opponentSignature else null,
                signedAt = if (opponentSigned) opponentSignedAt else null,
                rejected = status == ChallengeStatus.REJECTED,
                outcome = result?.opponentOutcome,
                forfeited = forfeitedBy == opponentId,
            ),
        ),
        bet = bet ?: Bet.Text(betContent),
        challengeDate = challengeDate,
        deadline = deadline,
        status = status,
        createdAt = createdAt,
        completedAt = completedAt,
    )
}

/**
 * 1:1 결과를 **역할로** 적는 테스트 어휘 — 삭제된 `ChallengeResult` 와 같은 네 값.
 * 기존 1:1 테스트가 시드·기대값을 "신청자 승" 처럼 역할로 적어 둔 것을 그대로 읽기 위해 있다.
 */
enum class PairResult(val challengerOutcome: Outcome, val opponentOutcome: Outcome) {
    CHALLENGER_WIN(Outcome.WIN, Outcome.LOSE),
    OPPONENT_WIN(Outcome.LOSE, Outcome.WIN),
    DRAW(Outcome.DRAW, Outcome.DRAW),
    BOTH_LOSE(Outcome.BOTH_LOSE, Outcome.BOTH_LOSE),
    ;

    companion object {
        fun of(challengerOutcome: Outcome?): PairResult? = challengerOutcome?.let { o -> entries.single { it.challengerOutcome == o } }
    }
}

/** 2명 챌린지의 상대(OPPONENT). */
val Challenge.opponent: Participant get() = participants.single { it.role == ParticipantRole.OPPONENT }
val Challenge.opponentId: Long get() = opponent.userId
val Challenge.challengerMission: String? get() = challenger.mission
val Challenge.opponentMission: String? get() = opponent.mission
val Challenge.result: PairResult? get() = PairResult.of(challenger.outcome)
val Challenge.forfeitedBy: Long? get() = participants.firstOrNull { it.forfeited }?.userId
