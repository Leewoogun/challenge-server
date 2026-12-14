package com.lwg.challenge.infra.repositoryimpl.point

import com.lwg.challenge.domain.point.PointLedgerEntry
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.infra.entity.point.PointLedgerEntity
import com.lwg.challenge.infra.jpa.point.PointLedgerJpaRepository
import org.springframework.stereotype.Component
import java.time.LocalDateTime

/**
 * `PointRepository` 의 JPA 구현 (point-bet). 잔액 변경 = 조건부 UPDATE 1문장 + 원장 1행.
 */
@Component
class PointRepositoryImpl(
    private val jpa: PointLedgerJpaRepository,
) : PointRepository {

    /**
     * 원장 행을 먼저 도메인으로 만들어 불변식(부호·challengeId)을 UPDATE **전에** 검사한다 — 잘못된 호출이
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
    ): Boolean {
        val entry = PointLedgerEntry(
            id = null,
            userId = userId,
            challengeId = challengeId,
            reason = reason,
            amount = amount,
            createdAt = at,
        )
        if (jpa.addPointsIfSufficient(userId, amount) == 0) return false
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
}
