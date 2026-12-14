package com.lwg.challenge.infra.jpa.point

import com.lwg.challenge.infra.entity.point.PointLedgerEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/**
 * `point_ledger` CRUD + `users.points` 잔액 접근 (point-bet). `PointRepositoryImpl` 만 사용.
 *
 * ## 🔴 `users.points` 를 여기서 native 로 다루는 이유
 *
 * `users.points` 는 `UserEntity` 에 **의도적으로 매핑하지 않는다** — 로그인의 사용자 MERGE(전 컬럼 UPDATE)가
 * 다른 트랜잭션의 차감·지급을 옛 값으로 덮는 lost update 를 막기 위해서다(계획서 D1). 엔티티 필드가 없으니
 * 잔액 접근은 native 쿼리뿐이고, 그 쿼리를 이 파일 한 곳에 가둔다. `UserJpaRepository` 에 points 를 두지 마라.
 */
interface PointLedgerJpaRepository : JpaRepository<PointLedgerEntity, Long> {

    fun findAllByUserIdOrderByIdAsc(userId: Long): List<PointLedgerEntity>

    fun findAllByChallengeIdOrderByIdAsc(challengeId: Long): List<PointLedgerEntity>

    /**
     * 잔액 조건부 변경 — **검사와 변경이 한 문장**(계약 §9). 영향 행 0 = 잔액 부족 또는 사용자 없음.
     * 사용자 행 잠금은 이 UPDATE 가 암묵적으로 건다.
     *
     * `clearAutomatically` 를 켜지 않는다 — 호출부 트랜잭션이 쥔 챌린지 엔티티를 분리시키면 안 된다.
     * `users.points` 는 어떤 엔티티에도 매핑돼 있지 않아 영속 컨텍스트와 어긋날 상태가 없다.
     */
    @Modifying
    @Query(
        value = "UPDATE users SET points = points + :amount WHERE id = :userId AND points + :amount >= 0",
        nativeQuery = true,
    )
    fun addPointsIfSufficient(
        @Param("userId") userId: Long,
        @Param("amount") amount: Long,
    ): Int

    /** 현재 잔액. 사용자 행이 없으면 null. */
    @Query(value = "SELECT points FROM users WHERE id = :userId", nativeQuery = true)
    fun findPoints(@Param("userId") userId: Long): Long?

    /**
     * 여러 사용자의 현재 잔액 — 행마다 `[id, points]`. 없는 id 는 행이 없다. 잠그지 않는다(N7 판정용 조회).
     * `users.points` 를 엔티티에 매핑하지 않으므로 [findPoints] 와 같은 native 경로다.
     */
    @Query(value = "SELECT id, points FROM users WHERE id IN (:userIds)", nativeQuery = true)
    fun findPointsByIds(@Param("userIds") userIds: Collection<Long>): List<Array<Any>>
}
