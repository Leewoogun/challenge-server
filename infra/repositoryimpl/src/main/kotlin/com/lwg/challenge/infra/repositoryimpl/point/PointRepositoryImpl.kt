package com.lwg.challenge.infra.repositoryimpl.point

import com.lwg.challenge.domain.point.PointLedgerEntry
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.infra.entity.point.PointLedgerEntity
import com.lwg.challenge.infra.jpa.point.PointLedgerJpaRepository
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Component
import java.time.LocalDateTime

/**
 * `PointRepository` 의 JPA 구현 (point-bet · point-ledger). 잔액 변경 = UPDATE 1문장 + 원장 1행.
 * 조건 세 갈래(조건부 / 새 음수 금지 / 무조건 — L19)는 포트 KDoc "잔액 경계".
 */
@Component
class PointRepositoryImpl(
    private val jpa: PointLedgerJpaRepository,
) : PointRepository {

    /**
     * 원장 행을 먼저 도메인으로 만들어 불변식(부호·challengeId·상대방)을 UPDATE **전에** 검사한다 — 잘못된 호출이
     * 잔액만 바꾸고 원장 INSERT 에서 실패하는 일이 없게(어차피 롤백되지만 실패 지점을 앞당긴다).
     *
     * `saveAndFlush` — UNIQUE 위반이 커밋 시점이 아니라 이 호출 지점에서 터지게 한다.
     */
    override fun change(
        userId: Long,
        challengeId: Long?,
        reason: PointReason,
        amount: Long,
        at: LocalDateTime,
        counterpartyUserId: Long?,
    ): Boolean {
        require(amount > 0 || !reason.hasDedicatedDebit) {
            "$reason 차감은 전용 메서드로(L19 — debitSettleReceiver / debitTransferPayer): userId=$userId, amount=$amount"
        }
        val entry = PointLedgerEntry(
            id = null,
            userId = userId,
            challengeId = challengeId,
            reason = reason,
            amount = amount,
            createdAt = at,
            counterpartyUserId = counterpartyUserId,
        )
        if (jpa.addPointsIfSufficient(userId, amount) == 0) return false
        jpa.saveAndFlush(PointLedgerEntity.fromDomain(entry))
        return true
    }

    override fun debitTransferPayer(userId: Long, challengeId: Long, receiverId: Long, amount: Long, at: LocalDateTime): Boolean {
        require(amount > 0) { "낸 금액은 양수: $amount" }
        val entry = PointLedgerEntry(
            id = null,
            userId = userId,
            challengeId = challengeId,
            reason = PointReason.BET_TRANSFER,
            amount = -amount,
            createdAt = at,
            counterpartyUserId = receiverId,
        )
        if (jpa.subtractPointsWithoutNewNegative(userId, amount) == 0) return false
        jpa.saveAndFlush(PointLedgerEntity.fromDomain(entry))
        return true
    }

    override fun debitSettleReceiver(userId: Long, payerId: Long, amount: Long, at: LocalDateTime): Boolean {
        require(amount > 0) { "확정 금액은 양수: $amount" }
        val entry = PointLedgerEntry(
            id = null,
            userId = userId,
            challengeId = null,
            reason = PointReason.SETTLE,
            amount = -amount,
            createdAt = at,
            counterpartyUserId = payerId,
        )
        if (jpa.subtractPointsUnconditionally(userId, amount) == 0) return false
        jpa.saveAndFlush(PointLedgerEntity.fromDomain(entry))
        return true
    }

    override fun balanceOf(userId: Long): Long? = jpa.findPoints(userId)

    override fun balancesOf(userIds: Collection<Long>): Map<Long, Long> {
        if (userIds.isEmpty()) return emptyMap()
        return jpa.findPointsByIds(userIds.toSet())
            .associate { row -> (row[0] as Number).toLong() to (row[1] as Number).toLong() }
    }

    override fun findLedgerByUser(userId: Long): List<PointLedgerEntry> =
        jpa.findAllByUserIdOrderByIdAsc(userId).map { it.toDomain() }

    override fun findLedgerByChallenge(challengeId: Long): List<PointLedgerEntry> =
        jpa.findAllByChallengeIdOrderByIdAsc(challengeId).map { it.toDomain() }

    /** 오름차순 하나씩 — 한 문장 `IN (...) FOR NO KEY UPDATE` 는 잠금 순서를 보장하지 않는다. */
    override fun lockUsers(userIds: Collection<Long>) {
        userIds.toSortedSet().forEach { jpa.lockUser(it) }
    }

    override fun friendBalancesOf(userId: Long): Map<Long, Long> =
        jpa.findFriendBalances(userId).associate { row -> (row[0] as Number).toLong() to (row[1] as Number).toLong() }

    override fun friendBalance(userId: Long, friendId: Long): Long = jpa.sumWithCounterparty(userId, friendId)

    override fun findFriendLedgerPage(
        userId: Long,
        friendId: Long,
        nextLedgerEntryId: Long?,
        limit: Int,
    ): List<PointLedgerEntry> {
        val rows = if (nextLedgerEntryId == null) {
            jpa.findAllByUserIdAndCounterpartyUserIdOrderByIdDesc(userId, friendId, Limit.of(limit))
        } else {
            jpa.findAllByUserIdAndCounterpartyUserIdAndIdLessThanEqualOrderByIdDesc(userId, friendId, nextLedgerEntryId, Limit.of(limit))
        }
        return rows.map { it.toDomain() }
    }

    override fun netTransfersOf(userId: Long, challengeIds: Collection<Long>): Map<Long, Long> {
        if (challengeIds.isEmpty()) return emptyMap()
        return jpa.sumTransfersByChallenge(userId, challengeIds.toSet())
            .associate { row -> (row[0] as Number).toLong() to (row[1] as Number).toLong() }
    }

    override fun findLockedChallengeIds(userId: Long): List<Long> =
        jpa.findLockedChallengeIds(userId).map { (it as Number).toLong() }
}
