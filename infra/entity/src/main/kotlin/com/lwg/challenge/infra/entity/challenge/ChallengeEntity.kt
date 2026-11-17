package com.lwg.challenge.infra.entity.challenge

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.challenge.Outcome
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDate
import com.lwg.challenge.core.time.KstTime
import java.time.LocalDateTime

/**
 * `challenges` 테이블 JPA 매핑. **챌린지 단위 값만** 들고 있다 (V15 이후).
 *
 * 누가·무슨 미션으로·어떤 결과였는지는 [ChallengeParticipantEntity] 행에 있다 — 옛 2인 컬럼
 * (`challenger_id`/`opponent_id`/`*_mission`/`result`/`forfeited_by`)은 V15 에서 지워졌다
 * (group-challenge-schema). 그래서 도메인 [Challenge] 는 이 엔티티 혼자서는 만들 수 없고
 * [toDomain] 이 참가자 행을 함께 받는다.
 *
 * `status` 는 VARCHAR enum name 으로 저장.
 */
@Entity
@Table(name = "challenges")
class ChallengeEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long? = null,

    @Column(name = "bet_content", nullable = false, columnDefinition = "TEXT")
    var betContent: String,

    @Column(name = "challenge_date", nullable = false)
    var challengeDate: LocalDate,

    @Column(name = "deadline", nullable = false)
    var deadline: LocalDateTime,

    @Column(name = "status", nullable = false, length = 20)
    var status: String,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: LocalDateTime = KstTime.now(),

    @Column(name = "completed_at")
    var completedAt: LocalDateTime? = null,
) {

    /**
     * 참가자 행을 역할로 읽어 **N=2 투영**인 도메인 [Challenge] 를 만든다 (group-challenge-schema).
     *
     * 🔴 역할 기준 `result` 는 저장되지 않는다 — challenger 행의 `outcome` 을
     * [ChallengeVerdict.resultOf] 로 되돌린 값이다. 규칙 사본을 여기 두지 않는다.
     *
     * 참가자가 CHALLENGER 1 + OPPONENT 1 이 아니면 `single` 이 던진다 — ①에는 그 외 모양이 없다.
     */
    fun toDomain(participants: Collection<ChallengeParticipantEntity>): Challenge {
        val challenger = participants.single { it.role == ChallengeParticipantEntity.ROLE_CHALLENGER }
        val opponent = participants.single { it.role == ChallengeParticipantEntity.ROLE_OPPONENT }
        return Challenge(
            id = id,
            challengerId = challenger.userId,
            opponentId = opponent.userId,
            challengerMission = checkNotNull(challenger.mission) {
                "신청자 미션은 신청 시점에 채워진다 (challengeId=$id)"
            },
            opponentMission = opponent.mission,
            betContent = betContent,
            challengeDate = challengeDate,
            deadline = deadline,
            status = runCatching { ChallengeStatus.valueOf(status) }.getOrDefault(ChallengeStatus.PENDING),
            result = challenger.outcome
                ?.let { runCatching { Outcome.valueOf(it) }.getOrNull() }
                ?.let(ChallengeVerdict::resultOf),
            createdAt = createdAt,
            completedAt = completedAt,
            forfeitedBy = participants.firstOrNull { it.forfeited }?.userId,
        )
    }

    companion object {
        /** 챌린지 단위 값만 옮긴다. 참가자 쪽은 저장소가 [ChallengeParticipantEntity] 로 따로 쓴다. */
        fun fromDomain(c: Challenge): ChallengeEntity = ChallengeEntity(
            id = c.id,
            betContent = c.betContent,
            challengeDate = c.challengeDate,
            deadline = c.deadline,
            status = c.status.name,
            createdAt = c.createdAt,
            completedAt = c.completedAt,
        )
    }
}
