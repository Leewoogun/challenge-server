package com.lwg.challenge.infra.repositoryimpl.contract

import com.lwg.challenge.domain.contract.Contract
import com.lwg.challenge.domain.contract.ContractRepository
import com.lwg.challenge.infra.entity.challenge.ChallengeParticipantEntity
import com.lwg.challenge.infra.entity.contract.ContractEntity
import com.lwg.challenge.infra.jpa.challenge.ChallengeParticipantJpaRepository
import com.lwg.challenge.infra.jpa.contract.ContractJpaRepository
import org.springframework.stereotype.Component

/**
 * 서명은 `contracts` 가 아니라 **참가자 행**에 있다 (V15, group-challenge-schema). 도메인 [Contract] 의
 * `challenger*`/`opponent*` 서명은 참가자 2행을 역할로 읽은 N=2 투영이다.
 *
 * 🔴 저장은 영속 상태의 참가자 행에서 **서명 두 컬럼만** 바꾼다 — 미션·결과는 `ChallengeRepositoryImpl` 몫이다.
 * 참가자 행은 챌린지 저장 때 이미 만들어져 있어야 한다(신청은 챌린지 → 계약서 순).
 */
@Component
class ContractRepositoryImpl(
    private val jpa: ContractJpaRepository,
    private val participantJpa: ChallengeParticipantJpaRepository,
) : ContractRepository {

    override fun findByChallengeId(challengeId: Long): Contract? =
        jpa.findByChallengeId(challengeId)?.toDomain(participantJpa.findAllByChallengeId(challengeId))

    override fun save(contract: Contract): Contract {
        val saved = jpa.save(ContractEntity.fromDomain(contract))
        val participants = participantJpa.findAllByChallengeId(contract.challengeId)
        participants.single { it.role == ChallengeParticipantEntity.ROLE_CHALLENGER }.apply {
            signatureData = contract.challengerSignatureData
            signedAt = contract.challengerSignedAt
        }
        participants.single { it.role == ChallengeParticipantEntity.ROLE_OPPONENT }.apply {
            signatureData = contract.opponentSignatureData
            signedAt = contract.opponentSignedAt
        }
        return saved.toDomain(participantJpa.saveAll(participants))
    }

    override fun deleteByChallengeId(challengeId: Long) {
        jpa.deleteByChallengeId(challengeId)
    }
}
