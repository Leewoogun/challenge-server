package com.lwg.challenge.infra.entity.challenge

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.BetType
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.Participant
import com.lwg.challenge.domain.challenge.ParticipantRole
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
 * [toDomain] 이 참가자 행을 함께 받는다. 거절 규칙 컬럼(`reject_rule`, V16)은 G29 로 V18 에서 삭제됐다 —
 * 거절은 항상 "남은 사람끼리" 다.
 *
 * `status` 는 VARCHAR enum name 으로 저장.
 *
 * ## 내기 = 세 컬럼 (V17, point-bet)
 *
 * 도메인 [Bet] 은 sealed 타입이고 DB 는 `bet_type`·`bet_content`·`bet_point` 세 컬럼이다.
 * "둘 중 하나만 있다" 는 DB `ck_challenges_bet` CHECK 가 지키므로, [toDomain] 은 어긋난 행을 만나면 던진다
(`role` 과 같은 취급). `burned_point` 는 정산된 POINT 판에만 채워진다.
 */
@Entity
@Table(name = "challenges")
class ChallengeEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long? = null,

    /** TEXT 내기 문구. POINT 면 null (V17). */
    @Column(name = "bet_content", columnDefinition = "TEXT")
    var betContent: String?,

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

    /** `BetType` enum name (V17). */
    @Column(name = "bet_type", nullable = false, length = 10)
    var betType: String = BetType.TEXT.name,

    /** POINT 내기 1인당 금액(≥1). TEXT 면 null (V17). */
    @Column(name = "bet_point")
    var betPoint: Long? = null,

    /** 정산 시 소멸한 포인트. 정산 전·TEXT 는 null (V17). */
    @Column(name = "burned_point")
    var burnedPoint: Long? = null,
) {

    /**
     * 참가자 행을 붙여 도메인 [Challenge] 를 만든다. 순서 = **신청자 → 행 id 순(= 초대 순)**.
     *
     * 모르는 `status` → PENDING, 모르는 `outcome` → null 로 삼키는 것은 ①(V15) 이전부터의 관대한 매핑을
     * 그대로 옮긴 것이다. `role` 은 CHECK/부분 유니크가 지키므로 모르는 값이면 던진다.
     */
    fun toDomain(participants: Collection<ChallengeParticipantEntity>): Challenge {
        val ordered = participants.sortedWith(
            compareBy<ChallengeParticipantEntity> { it.role != ChallengeParticipantEntity.ROLE_CHALLENGER }
                .thenBy { it.id ?: Long.MAX_VALUE },
        )
        return Challenge(
            id = id,
            participants = ordered.map { it.toDomain() },
            bet = toBet(),
            challengeDate = challengeDate,
            deadline = deadline,
            status = runCatching { ChallengeStatus.valueOf(status) }.getOrDefault(ChallengeStatus.PENDING),
            createdAt = createdAt,
            completedAt = completedAt,
            burnedPoint = burnedPoint,
        )
    }

    private fun toBet(): Bet = when (BetType.valueOf(betType)) {
        BetType.TEXT -> Bet.Text(checkNotNull(betContent) { "TEXT 내기인데 bet_content 가 null: challenge=$id" })
        BetType.POINT -> Bet.Point(checkNotNull(betPoint) { "POINT 내기인데 bet_point 가 null: challenge=$id" })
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
        payout = payout,
    )

    companion object {
        /** 챌린지 단위 값만 옮긴다. 참가자 쪽은 저장소가 [ChallengeParticipantEntity] 로 따로 쓴다. */
        fun fromDomain(c: Challenge): ChallengeEntity = ChallengeEntity(
            id = c.id,
            betContent = (c.bet as? Bet.Text)?.content,
            challengeDate = c.challengeDate,
            deadline = c.deadline,
            status = c.status.name,
            createdAt = c.createdAt,
            completedAt = c.completedAt,
            betType = c.bet.type.name,
            betPoint = (c.bet as? Bet.Point)?.amount,
            burnedPoint = c.burnedPoint,
        )
    }
}
