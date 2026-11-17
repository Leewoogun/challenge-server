package com.lwg.challenge.infra.entity.contract

import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.contract.Contract
import com.lwg.challenge.infra.entity.challenge.ChallengeParticipantEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime

/**
 * `contracts` 테이블 JPA 매핑. 본문과 완결 여부만 들고 있다.
 *
 * 서명은 V15 에서 **참가자 행**(`challenge_participants.signature_data` / `signed_at`)으로 옮겨졌다
 * (group-challenge-schema). 그래서 도메인 [Contract] 는 [toDomain] 이 참가자 행을 함께 받아 만든다.
 * 서명 형식(벡터 스트로크 JSON)은 V7·V15 컬럼 주석에 있다.
 */
@Entity
@Table(name = "contracts")
class ContractEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long? = null,

    @Column(name = "challenge_id", nullable = false, unique = true)
    var challengeId: Long,

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    var content: String,

    @Column(name = "is_finalized", nullable = false)
    var isFinalized: Boolean = false,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: LocalDateTime = KstTime.now(),
) {

    /** 서명은 참가자 행을 역할로 읽는다 — `ChallengeEntity.toDomain` 과 같은 N=2 투영. */
    fun toDomain(participants: Collection<ChallengeParticipantEntity>): Contract {
        val challenger = participants.single { it.role == ChallengeParticipantEntity.ROLE_CHALLENGER }
        val opponent = participants.single { it.role == ChallengeParticipantEntity.ROLE_OPPONENT }
        return Contract(
            id = id,
            challengeId = challengeId,
            content = content,
            challengerSignatureData = challenger.signatureData,
            challengerSignedAt = challenger.signedAt,
            opponentSignatureData = opponent.signatureData,
            opponentSignedAt = opponent.signedAt,
            isFinalized = isFinalized,
            createdAt = createdAt,
        )
    }

    companion object {
        /** 계약서 단위 값만 옮긴다. 서명은 저장소가 참가자 행에 쓴다. */
        fun fromDomain(c: Contract): ContractEntity = ContractEntity(
            id = c.id,
            challengeId = c.challengeId,
            content = c.content,
            isFinalized = c.isFinalized,
            createdAt = c.createdAt,
        )
    }
}
