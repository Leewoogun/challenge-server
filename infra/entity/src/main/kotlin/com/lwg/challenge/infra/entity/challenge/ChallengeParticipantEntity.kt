package com.lwg.challenge.infra.entity.challenge

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime

/**
 * `challenge_participants` 테이블 JPA 매핑 (V15, group-challenge-schema).
 *
 * 참가자 1명 = 1행. 1:1 챌린지는 [ROLE_CHALLENGER] 1행 + [ROLE_OPPONENT] 1행이다.
 *
 * ## 🔴 컬럼마다 쓰는 저장소가 다르다
 *
 * - `mission` / `outcome` / `forfeited` — `ChallengeRepositoryImpl` (챌린지 저장)
 * - `signature_data` / `signed_at` — `ContractRepositoryImpl` (계약서 저장)
 *
 * 둘 다 **영속 상태의 행을 읽어 자기 컬럼만** 바꾼다. 분리된 엔티티를 merge 하면 남의 컬럼을
 * 옛 값으로 덮는다.
 *
 * `challenges` 와 association 매핑을 두지 않는다 — `ChallengeEntity` 가 users 를 Long 으로만 드는 것과
 * 같은 선택이다.
 */
@Entity
@Table(name = "challenge_participants")
class ChallengeParticipantEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long? = null,

    @Column(name = "challenge_id", nullable = false)
    var challengeId: Long,

    @Column(name = "user_id", nullable = false)
    var userId: Long,

    /** [ROLE_CHALLENGER] / [ROLE_OPPONENT]. */
    @Column(name = "role", nullable = false, length = 20)
    var role: String,

    /** OPPONENT 는 수락 전까지 null. */
    @Column(name = "mission", columnDefinition = "TEXT")
    var mission: String? = null,

    /** 벡터 스트로크 JSON. null = 미서명. */
    @Column(name = "signature_data", columnDefinition = "TEXT")
    var signatureData: String? = null,

    @Column(name = "signed_at")
    var signedAt: LocalDateTime? = null,

    /** `Outcome` enum name. null = 판정 전. */
    @Column(name = "outcome", length = 20)
    var outcome: String? = null,

    @Column(name = "forfeited", nullable = false)
    var forfeited: Boolean = false,
) {
    companion object {
        const val ROLE_CHALLENGER = "CHALLENGER"
        const val ROLE_OPPONENT = "OPPONENT"
    }
}
