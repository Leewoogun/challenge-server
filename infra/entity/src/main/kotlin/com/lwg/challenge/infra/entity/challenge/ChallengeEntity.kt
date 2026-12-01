package com.lwg.challenge.infra.entity.challenge

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.Participant
import com.lwg.challenge.domain.challenge.ParticipantRole
import com.lwg.challenge.domain.challenge.RejectRule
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
 * [toDomain] 이 참가자 행을 함께 받는다. 거절 시 규칙(`reject_rule`)은 챌린지 단위라 여기 있다(V16).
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

    /** `RejectRule` enum name (V16). */
    @Column(name = "reject_rule", nullable = false, length = 20)
    var rejectRule: String = RejectRule.CANCEL_ALL.name,
) {

    /**
     * 참가자 행을 붙여 도메인 [Challenge] 를 만든다. 순서 = **신청자 → 행 id 순(= 초대 순)**.
     *
     * 모르는 `status` → PENDING, 모르는 `outcome` → null 로 삼키는 것은 ①(V15) 이전부터의 관대한 매핑을
     * 그대로 옮긴 것이다. `role`·`reject_rule` 은 CHECK/부분 유니크가 지키므로 모르는 값이면 던진다.
     */
    fun toDomain(participants: Collection<ChallengeParticipantEntity>): Challenge {
        val ordered = participants.sortedWith(
            compareBy<ChallengeParticipantEntity> { it.role != ChallengeParticipantEntity.ROLE_CHALLENGER }
                .thenBy { it.id ?: Long.MAX_VALUE },
        )
        return Challenge(
            id = id,
            participants = ordered.map { it.toDomain() },
            betContent = betContent,
            challengeDate = challengeDate,
            deadline = deadline,
            status = runCatching { ChallengeStatus.valueOf(status) }.getOrDefault(ChallengeStatus.PENDING),
            rejectRule = RejectRule.valueOf(rejectRule),
            createdAt = createdAt,
            completedAt = completedAt,
        )
    }

    private fun ChallengeParticipantEntity.toDomain(): Participant = Participant(
        userId = userId,
        role = ParticipantRole.valueOf(role),
        mission = mission,
        signatureData = signatureData,
        signedAt = signedAt,
        rejected = rejected,
        outcome = outcome?.let { runCatching { Outcome.valueOf(it) }.getOrNull() },
        forfeited = forfeited,
    )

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
            rejectRule = c.rejectRule.name,
        )
    }
}
