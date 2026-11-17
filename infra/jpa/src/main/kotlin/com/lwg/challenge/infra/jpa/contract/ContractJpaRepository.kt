package com.lwg.challenge.infra.jpa.contract

import com.lwg.challenge.infra.entity.contract.ContractEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/**
 * contracts 테이블 CRUD. 모듈 외부에 노출되지 않음 (`ContractRepositoryImpl` · `ChallengeRepositoryImpl` 만 사용).
 */
interface ContractJpaRepository : JpaRepository<ContractEntity, Long> {
    fun findByChallengeId(challengeId: Long): ContractEntity?
    fun deleteByChallengeId(challengeId: Long)

    /**
     * 회원탈퇴의 보낸 PENDING 일괄 삭제 전용 — 챌린지보다 **먼저** 지운다(FK 에 ON DELETE 없음, V7).
     * 벌크 DELETE 라 영속 컨텍스트를 거치지 않는다.
     */
    @Modifying
    @Query("DELETE FROM ContractEntity k WHERE k.challengeId IN (:challengeIds)")
    fun deleteAllByChallengeIdIn(@Param("challengeIds") challengeIds: Collection<Long>): Int
}
