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
 * 참가자 1명 = 1행. 1:1 챌린지는 [ROLE_CHALLENGER] 1행 + [ROLE_OPPONENT] 1행이고,
 * 그룹은 [ROLE_CHALLENGER] 1행 + [ROLE_OPPONENT] 2~4행이다. **행 id 순서 = 초대 순서**(신청자가 먼저 INSERT 된다).
 *
 * ## 쓰는 저장소는 `ChallengeRepositoryImpl` 하나다 (group-challenge)
 *
 * ①에서는 서명 두 컬럼을 `ContractRepositoryImpl` 이 따로 썼다. 같은 행을 두 저장소가 나눠 쓰면 분리된 엔티티
 * merge 로 남의 컬럼을 옛 값으로 덮을 수 있어 조심해야 했는데, 서명이 도메인 `Participant` 로 옮겨 오면서
 * 그 구조 자체가 없어졌다.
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

    /** 거절했거나 "지금 시작"으로 빠졌다 (V16). `signedAt` 과 동시에 참일 수 없다(CHECK). */
    @Column(name = "rejected", nullable = false)
    var rejected: Boolean = false,

    /** 정산으로 받은 포인트 (V17, point-bet). 정산된 POINT 판의 SIGNED 전원 non-null(0 포함), 그 외 null. */
    @Column(name = "payout")
    var payout: Long? = null,
) {
    companion object {
        const val ROLE_CHALLENGER = "CHALLENGER"
        const val ROLE_OPPONENT = "OPPONENT"
    }
}
