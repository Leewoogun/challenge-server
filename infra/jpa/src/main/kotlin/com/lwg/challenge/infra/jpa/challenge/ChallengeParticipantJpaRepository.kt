package com.lwg.challenge.infra.jpa.challenge

import com.lwg.challenge.infra.entity.challenge.ChallengeParticipantEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/**
 * challenge_participants 테이블 CRUD (V15, group-challenge-schema). 모듈 외부에 노출되지 않음 —
 * `ChallengeRepositoryImpl` / `ContractRepositoryImpl` / `FriendChallengeRepositoryImpl` 만 사용한다.
 */
interface ChallengeParticipantJpaRepository : JpaRepository<ChallengeParticipantEntity, Long> {

    fun findAllByChallengeId(challengeId: Long): List<ChallengeParticipantEntity>

    /** 목록 조회의 참가자 일괄 적재 — 챌린지 N건에 쿼리 1회. 빈 컬렉션 가드는 호출부. */
    fun findAllByChallengeIdIn(challengeIds: Collection<Long>): List<ChallengeParticipantEntity>

    /**
     * 챌린지 물리 삭제 직전에 부른다 — FK 에 ON DELETE 가 없다(V15, V7 과 같은 판단).
     * 벌크 DELETE 라 영속 컨텍스트를 거치지 않는다. 호출부는 삭제 후 이 행들을 다시 읽지 않는다.
     */
    @Modifying
    @Query("DELETE FROM ChallengeParticipantEntity p WHERE p.challengeId IN (:challengeIds)")
    fun deleteAllByChallengeIdIn(@Param("challengeIds") challengeIds: Collection<Long>): Int
}
