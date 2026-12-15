package com.lwg.challenge.infra.jpa.point

import com.lwg.challenge.infra.entity.point.LedgerSettlementEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/** `point_settlements` CRUD (point-ledger). `LedgerSettlementRepositoryImpl` 만 사용. */
interface LedgerSettlementJpaRepository : JpaRepository<LedgerSettlementEntity, Long> {

    /** 쌍의 미확정 행 — 부분 유니크 `uq_point_settlements_open_pair` 와 같은 식(LEAST/GREATEST)이라 그 인덱스를 탄다. */
    @Query(
        value = "SELECT * FROM point_settlements WHERE confirmed_at IS NULL " +
            "AND LEAST(payer_id, receiver_id) = LEAST(:a, :b) AND GREATEST(payer_id, receiver_id) = GREATEST(:a, :b)",
        nativeQuery = true,
    )
    fun findOpenBetween(@Param("a") userA: Long, @Param("b") userB: Long): LedgerSettlementEntity?

    @Query(
        value = "SELECT * FROM point_settlements WHERE confirmed_at IS NULL AND (payer_id = :userId OR receiver_id = :userId)",
        nativeQuery = true,
    )
    fun findOpenInvolving(@Param("userId") userId: Long): List<LedgerSettlementEntity>
}
