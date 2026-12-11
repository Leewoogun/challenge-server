package com.lwg.challenge.domain.challenge

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 챌린지 도메인 모델. JPA 무관.
 *
 * `challenges` 행 1개 + `challenge_participants` 행 N개(2~5)다 (group-challenge, 결정 G2 — 1:1 = 참가자 2명).
 * ①(group-challenge-schema)에서는 이 모델이 2인 모양을 유지한 채 영속 계층이 N=2 로 투영했고, ②에서
 * 참가자 목록으로 바뀌었다.
 *
 * - `id == null` ⇒ 신규.
 * - [participants] 는 **신청자 → 초대 순**이다. 초대 순 = 생성 요청의 `opponentIds` 순서 = 참가자 행 id 순.
 *   화면 순서(나 → 신청자 → 초대 순)는 [orderedFor] 가 만든다 — 앱이 정렬하지 않는다(계약 §0.4).
 * - 결과는 참가자별([Participant.outcome])이다. 역할 기준 결과(`CHALLENGER_WIN` 등)는 N명에서 정의되지 않아
 *   모델에서 사라졌다.
 *
 * `deadline` 은 DB 의 `TIMESTAMP` (no tz). **KST 로 간주**하여 저장/응답한다 (ADR-0010).
 * 시각 취득은 반드시 `Clock`(KST) 또는 `KstTime` 을 통해서만 한다.
 *
 * ## 기권 시각 컬럼이 없다 (V12 근거 승계)
 *
 * 1:1 기권은 즉시 `COMPLETED` 라 [completedAt] 이 기권 시각이다. 그룹에서 남은 사람이 2명 이상이면 기권해도
 * 챌린지가 끝나지 않는데, 그 시각을 쓰는 화면이 없어 [Participant.forfeited] 불리언으로 둔다.
 */
data class Challenge(
    val id: Long?,
    val participants: List<Participant>,
    /** 내기 (point-bet). 생성 후 바뀌지 않는다. */
    val bet: Bet,
    val challengeDate: LocalDate,
    val deadline: LocalDateTime,
    val status: ChallengeStatus,
    val createdAt: LocalDateTime,
    val completedAt: LocalDateTime?,
    /**
     * 정산 시 소멸한 포인트 (point-bet, 계약 §6). 정산 전·TEXT 는 null.
     * 정산된 POINT 판은 받는 사람(WIN/DRAW)이 없으면 [pot] 전체, 있으면 0.
     */
    val burnedPoint: Long? = null,
) {
    init {
        require(participants.size >= 2) { "참가자는 2명 이상이다: ${participants.size} (challengeId=$id)" }
        require(participants.first().role == ParticipantRole.CHALLENGER) {
            "참가자 목록은 신청자로 시작한다 (challengeId=$id)"
        }
        require(participants.count { it.role == ParticipantRole.CHALLENGER } == 1) {
            "신청자는 정확히 1명이다 (challengeId=$id)"
        }
        require(participants.map { it.userId }.toSet().size == participants.size) {
            "같은 사람이 두 번 참가할 수 없다 (challengeId=$id)"
        }
        if (bet is Bet.Text) {
            require(burnedPoint == null && participants.all { it.payout == null }) {
                "TEXT 내기에는 정산 값(burnedPoint·payout)이 없다 (challengeId=$id)"
            }
        }
        require(burnedPoint == null || burnedPoint >= 0) { "burnedPoint 는 0 이상: $burnedPoint (challengeId=$id)" }
    }

    /**
     * 판돈 = 서명한 사람 수 × 1인당 금액 (계약 §3 `pot`). TEXT 면 null.
     * 서명 수가 바뀌는 PENDING 동안에도 그 시점 서명 수로 계산된다.
     */
    val pot: Long?
        get() = (bet as? Bet.Point)?.let { Math.multiplyExact(it.amount, signed.size.toLong()) }

    val challenger: Participant get() = participants.first()

    val challengerId: Long get() = challenger.userId

    /** 계약 당사자 — 서명한 사람. 판정·인증·기권·전적은 이 사람들만 센다 (계약 §0.2). */
    val signed: List<Participant> get() = participants.filter { it.response == ParticipantResponse.SIGNED }

    fun participantOf(userId: Long): Participant? = participants.firstOrNull { it.userId == userId }

    /**
     * 화면 순서 — **나 → 신청자 → 나머지(초대 순)**. 내가 신청자면 나 → 나머지 (design §1-3, 계약 §0.4).
     * [viewerId] 가 참가자가 아니면 [participants] 순서 그대로다.
     */
    fun orderedFor(viewerId: Long): List<Participant> {
        val me = participantOf(viewerId) ?: return participants
        return listOf(me) + participants.filter { it.userId != viewerId }
    }

    /** [userId] 참가자 한 명을 [transform] 으로 바꾼 사본. 참가자가 아니면 던진다. */
    fun updateParticipant(userId: Long, transform: (Participant) -> Participant): Challenge {
        check(participantOf(userId) != null) { "참가자가 아니다 (challengeId=$id, userId=$userId)" }
        return copy(participants = participants.map { if (it.userId == userId) transform(it) else it })
    }
}

/**
 * 참가자 1명 (V15 `challenge_participants` 1행).
 *
 * 응답 상태는 저장하지 않고 [response] 로 파생한다 — 수락 = 서명 원자(soul-oath)라 `signedAt` 이 곧 "수락했다" 이고,
 * 거절 표지([rejected], V16)만 더했다. 상태를 따로 두면 서명·거절과 출처가 셋이 된다.
 */
data class Participant(
    val userId: Long,
    val role: ParticipantRole,
    /** OPPONENT 는 수락 전까지 null — 수락하며 직접 입력한다. */
    val mission: String?,
    /** 벡터 스트로크 JSON. null = 미서명. 형식은 `SignatureValidator` KDoc. */
    val signatureData: String?,
    val signedAt: LocalDateTime?,
    /** 거절했거나 "지금 시작"(G9)으로 빠졌다. `signedAt` 과 동시에 성립하지 않는다(V16 CHECK). */
    val rejected: Boolean,
    /** 이 사람 관점 결과. 판정 전 null. 진행 중 그룹의 기권자는 기권 즉시 LOSE (G4). */
    val outcome: Outcome?,
    val forfeited: Boolean,
    /**
     * 정산으로 받은 포인트 (point-bet). 정산된 POINT 판의 SIGNED 전원 non-null(0 포함).
     * TEXT·정산 전·미서명은 null.
     */
    val payout: Long? = null,
) {
    init {
        require(payout == null || payout >= 0) { "payout 은 0 이상: $payout (userId=$userId)" }
    }

    val response: ParticipantResponse
        get() = when {
            signedAt != null -> ParticipantResponse.SIGNED
            rejected -> ParticipantResponse.REJECTED
            else -> ParticipantResponse.WAITING
        }

    companion object {
        /** 생성 시점의 초대받은 사람 — 아무것도 정해지지 않았다. */
        fun invited(userId: Long): Participant = Participant(
            userId = userId,
            role = ParticipantRole.OPPONENT,
            mission = null,
            signatureData = null,
            signedAt = null,
            rejected = false,
            outcome = null,
            forfeited = false,
        )
    }
}

/** wire/DB 값은 ①의 어휘 그대로다 — N≥3 에서 OPPONENT 는 "초대받은 사람" 이다(spec 비범위: 이름 변경). */
enum class ParticipantRole { CHALLENGER, OPPONENT }

/** 계약 §0.2. */
enum class ParticipantResponse { SIGNED, WAITING, REJECTED }

enum class ChallengeStatus {
    PENDING,
    ACCEPTED,
    REJECTED,
    CONTRACT_SIGNING,
    IN_PROGRESS,
    COMPLETED,
    EXPIRED,
}
