package com.lwg.challenge.infra.jpa.point

import com.lwg.challenge.infra.entity.point.PointLedgerEntity
import org.springframework.data.domain.Limit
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
     * 잔액 조건부 변경 — **검사와 변경이 한 문장**(계약 §9). 차감은 결과 ≥ 0 일 때만, 증가는 항상(L19 — 음수인 사람에게도
     * 환불·해제가 들어가야 한다). 영향 행 0 = 잔액 부족 또는 사용자 없음. 사용자 행 잠금은 이 UPDATE 가 암묵적으로 건다.
     *
     * `clearAutomatically` 를 켜지 않는다 — 호출부 트랜잭션이 쥔 챌린지 엔티티를 분리시키면 안 된다.
     * `users.points` 는 어떤 엔티티에도 매핑돼 있지 않아 영속 컨텍스트와 어긋날 상태가 없다.
     */
    @Modifying
    @Query(
        value = "UPDATE users SET points = points + :amount WHERE id = :userId AND (:amount > 0 OR points + :amount >= 0)",
        nativeQuery = true,
    )
    fun addPointsIfSufficient(
        @Param("userId") userId: Long,
        @Param("amount") amount: Long,
    ): Int

    /**
     * 판 종료 낸 사람 차감(L19) — **새로 음수가 되지 않을 때만**: 이미 음수거나, 빼도 0 이상. `PointRepository.debitTransferPayer`.
     * [amount] 는 양수(뺄 금액).
     */
    @Modifying
    @Query(
        value = "UPDATE users SET points = points - :amount WHERE id = :userId AND (points < 0 OR points - :amount >= 0)",
        nativeQuery = true,
    )
    fun subtractPointsWithoutNewNegative(
        @Param("userId") userId: Long,
        @Param("amount") amount: Long,
    ): Int

    /**
     * 🔴 **무조건** 차감(L19) — SETTLE 받는 쪽 전용(`PointRepository.debitSettleReceiver`). 잔액이 음수가 될 수 있는 유일한 문장.
     * [amount] 는 양수(뺄 금액). 영향 행 0 = 사용자 없음.
     */
    @Modifying
    @Query(value = "UPDATE users SET points = points - :amount WHERE id = :userId", nativeQuery = true)
    fun subtractPointsUnconditionally(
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

    // ─── point-ledger ─────────────────────────────────────────────────

    /**
     * 사용자 행 1개 잠금(point-ledger — 정산·탈퇴). `FOR NO KEY UPDATE` 인 이유는 `PointRepository.lockUsers` KDoc.
     * 없는 id 면 null.
     */
    @Query(value = "SELECT id FROM users WHERE id = :userId FOR NO KEY UPDATE", nativeQuery = true)
    fun lockUser(@Param("userId") userId: Long): Long?

    /** 뷰 `friend_point_balances` (V19, L15) — 행마다 `[friend_id, balance]`. */
    @Query(value = "SELECT friend_id, balance FROM friend_point_balances WHERE user_id = :userId", nativeQuery = true)
    fun findFriendBalances(@Param("userId") userId: Long): List<Array<Any>>

    /** 한 쌍의 장부 — 원장 상대방 행 합(뷰와 같은 식). 인덱스 `idx_point_ledger_counterparty` 를 탄다. */
    @Query(
        value = "SELECT COALESCE(SUM(amount), 0) FROM point_ledger WHERE user_id = :userId AND counterparty_user_id = :friendId",
        nativeQuery = true,
    )
    fun sumWithCounterparty(@Param("userId") userId: Long, @Param("friendId") friendId: Long): Long

    /** 친구별 장부 첫 페이지 — id 내림차순. */
    fun findAllByUserIdAndCounterpartyUserIdOrderByIdDesc(userId: Long, counterpartyUserId: Long, limit: Limit): List<PointLedgerEntity>

    /** 친구별 장부 다음 페이지 — id ≤ 커서(포함 경계), id 내림차순. */
    fun findAllByUserIdAndCounterpartyUserIdAndIdLessThanEqualOrderByIdDesc(
        userId: Long,
        counterpartyUserId: Long,
        id: Long,
        limit: Limit,
    ): List<PointLedgerEntity>

    /** 챌린지별 내 BET_TRANSFER 합 — 행마다 `[challenge_id, sum]`. */
    @Query(
        value = "SELECT challenge_id, SUM(amount) FROM point_ledger " +
            "WHERE user_id = :userId AND reason = 'BET_TRANSFER' AND challenge_id IN (:challengeIds) GROUP BY challenge_id",
        nativeQuery = true,
    )
    fun sumTransfersByChallenge(
        @Param("userId") userId: Long,
        @Param("challengeIds") challengeIds: Collection<Long>,
    ): List<Array<Any>>

    /** 판돈이 아직 묶인 챌린지 — BET_LOCK 이 있고 해제·환불·(레거시)지급이 없다. id 내림차순. */
    @Query(
        value = "SELECT challenge_id FROM point_ledger WHERE user_id = :userId AND challenge_id IS NOT NULL " +
            "GROUP BY challenge_id " +
            "HAVING COUNT(*) FILTER (WHERE reason = 'BET_LOCK') > 0 " +
            "AND COUNT(*) FILTER (WHERE reason IN ('BET_REFUND', 'BET_RELEASE', 'BET_PAYOUT')) = 0 " +
            "ORDER BY challenge_id DESC",
        nativeQuery = true,
    )
    fun findLockedChallengeIds(@Param("userId") userId: Long): List<Long>
}
