package com.lwg.challenge.infra.jpa.friendrecord

import com.lwg.challenge.infra.entity.challenge.ChallengeEntity
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.time.LocalDateTime

/**
 * 특정 친구와의 challenges 조회 (friend-record). 모듈 외부에 노출되지 않음
 * (`FriendChallengeRepositoryImpl` 만 사용).
 *
 * `ChallengeJpaRepository` 와 같은 엔티티를 보지만 CRUD 가 필요 없어 `Repository` 만 상속한다.
 * 왜 따로 두는지는 `FriendChallengeRepository` KDoc.
 *
 * 🔴 **네 쿼리의 두 사람 조건이 같아야 한다** — 스코어와 목록의 불변식이 이 조건의 동일성에 서 있다.
 * 조건은 *"두 사람이 모두 참가자인 챌린지"* 다(V15, group-challenge-schema). ①에서는 참가자가 2명뿐이라
 * 옛 양방향 OR 와 같은 집합이다.
 * `status` 는 `ChallengeJpaRepository` 와 같은 이유로 리터럴이다(파라미터로 열면 조용히 빈 결과가 된다).
 */
interface FriendChallengeJpaRepository : Repository<ChallengeEntity, Long> {

    /**
     * 반환 컬럼: 신청자 user_id(Long), 신청자 outcome(String), count(Long).
     *
     * 역할 기준 결과는 V15 이후 저장되지 않는다 — **신청자 행의 outcome** 을 집계하고, 구현체가
     * `ChallengeVerdict.resultOf` 로 `CompletedResultCount.result` 를 되돌린다.
     * 관점 환산(`CASE WHEN ... THEN 'WIN'`)을 SQL 에 쓰지 않는다 — `CompletedResultCount` KDoc.
     */
    @Query(
        """
        SELECT ch.userId, ch.outcome, COUNT(c)
          FROM ChallengeEntity c, ChallengeParticipantEntity ch
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :me)
           AND c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :friendId)
           AND ch.challengeId = c.id
           AND ch.role = 'CHALLENGER'
           AND c.status = 'COMPLETED'
         GROUP BY ch.userId, ch.outcome
        """,
    )
    fun countCompletedResults(
        @Param("me") me: Long,
        @Param("friendId") friendId: Long,
    ): List<Array<Any?>>

    /** 2차 키 `id` 는 deadline 동률에서 순서를 고정한다. */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :me)
           AND c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :friendId)
           AND ((c.status = 'PENDING' AND c.deadline > :now) OR c.status = 'IN_PROGRESS')
         ORDER BY c.deadline ASC, c.id ASC
        """,
    )
    fun findOngoing(
        @Param("me") me: Long,
        @Param("friendId") friendId: Long,
        @Param("now") now: LocalDateTime,
    ): List<ChallengeEntity>

    /**
     * 첫 페이지. 커서가 없는 경우를 `:next IS NULL OR` 로 합치지 않고 나눈 이유는
     * `NotificationJpaRepository.findFirstPageByUserId` 와 같다(null 바인딩 타입 추론 문제를 피한다).
     *
     * @param pageable **LIMIT 전용** — 정렬은 `ORDER BY` 가 정한다. `List` 반환이라 COUNT 쿼리가 없다.
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :me)
           AND c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :friendId)
           AND c.status = 'COMPLETED'
         ORDER BY c.id DESC
        """,
    )
    fun findCompletedFirstPage(
        @Param("me") me: Long,
        @Param("friendId") friendId: Long,
        pageable: Pageable,
    ): List<ChallengeEntity>

    /**
     * 다음 페이지 — 🔴 **포함 경계(`<=`)** (ADR-0014 §3). `nextChallengeId` 는 직전 응답의
     * *다음 페이지 첫 항목의 id* 라 그 행 자신이 이 페이지의 첫 행이다. `<` 면 경계마다 1건씩 빠진다.
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :me)
           AND c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :friendId)
           AND c.status = 'COMPLETED'
           AND c.id <= :nextChallengeId
         ORDER BY c.id DESC
        """,
    )
    fun findCompletedPageFrom(
        @Param("me") me: Long,
        @Param("friendId") friendId: Long,
        @Param("nextChallengeId") nextChallengeId: Long,
        pageable: Pageable,
    ): List<ChallengeEntity>
}
