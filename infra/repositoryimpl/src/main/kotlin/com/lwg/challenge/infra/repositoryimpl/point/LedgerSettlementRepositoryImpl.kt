package com.lwg.challenge.infra.repositoryimpl.point

import com.lwg.challenge.domain.point.LedgerSettlement
import com.lwg.challenge.domain.point.LedgerSettlementRepository
import com.lwg.challenge.infra.entity.point.LedgerSettlementEntity
import com.lwg.challenge.infra.jpa.point.LedgerSettlementJpaRepository
import org.springframework.stereotype.Component

/** [LedgerSettlementRepository] 의 JPA 구현 (point-ledger). */
@Component
class LedgerSettlementRepositoryImpl(
    private val jpa: LedgerSettlementJpaRepository,
) : LedgerSettlementRepository {

    override fun findOpenBetween(userA: Long, userB: Long): LedgerSettlement? =
        jpa.findOpenBetween(userA, userB)?.toDomain()

    override fun findOpenInvolving(userId: Long): List<LedgerSettlement> =
        jpa.findOpenInvolving(userId).map { it.toDomain() }

    /**
     * 기존 행이면 created_at 을 보존한다(`fromDomain` 은 새 시각을 채우므로 영속 행의 값을 옮겨 담는다).
     * `saveAndFlush` — 부분 유니크 위반이 커밋이 아니라 이 지점에서 터지게.
     */
    override fun save(settlement: LedgerSettlement): LedgerSettlement {
        val entity = settlement.id?.let { id -> jpa.findById(id).orElse(null) }?.apply {
            payerId = settlement.payerId
            receiverId = settlement.receiverId
            amount = settlement.amount
            sentAt = settlement.sentAt
            confirmedAt = settlement.confirmedAt
        } ?: LedgerSettlementEntity.fromDomain(settlement)
        return jpa.saveAndFlush(entity).toDomain()
    }

    override fun deleteById(id: Long) {
        jpa.deleteById(id)
        jpa.flush()
    }
}
