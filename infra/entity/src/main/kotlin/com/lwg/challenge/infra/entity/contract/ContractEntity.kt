package com.lwg.challenge.infra.entity.contract

import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.contract.Contract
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
 * (group-challenge-schema). ②에서 도메인 서명도 `Participant` 로 옮겨 이 엔티티와 도메인이 다시 1:1 이다.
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

    fun toDomain(): Contract = Contract(
        id = id,
        challengeId = challengeId,
        content = content,
        isFinalized = isFinalized,
        createdAt = createdAt,
    )

    companion object {
        fun fromDomain(c: Contract): ContractEntity = ContractEntity(
            id = c.id,
            challengeId = c.challengeId,
            content = c.content,
            isFinalized = c.isFinalized,
            createdAt = c.createdAt,
        )
    }
}
