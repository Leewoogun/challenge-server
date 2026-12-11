package com.lwg.challenge.infra.repositoryimpl.challenge

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.infra.entity.challenge.ChallengeEntity
import com.lwg.challenge.infra.entity.challenge.ChallengeParticipantEntity
import com.lwg.challenge.infra.jpa.challenge.ChallengeJpaRepository
import com.lwg.challenge.infra.jpa.challenge.ChallengeParticipantJpaRepository
import com.lwg.challenge.infra.jpa.contract.ContractJpaRepository
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * `ChallengeRepository` 의 JPA 구현.
 *
 * ## 참가자 행이 여기서 조립·저장된다 (V15, group-challenge-schema)
 *
 * 도메인 [Challenge] 는 `challenges` 행 + 참가자 N행이다(group-challenge).
 * - 읽기: 챌린지를 뽑은 뒤 참가자를 **한 번에** 적재해 붙인다(목록 N건에 쿼리 +1).
 * - 쓰기: [syncParticipants] 가 참가자 행의 **모든 컬럼**(미션·서명·거절·결과·기권·지급액)을 쓴다 — 참가자를 쓰는
 *   저장소는 여기 하나다.
 */
@Component
class ChallengeRepositoryImpl(
    private val jpa: ChallengeJpaRepository,
    private val participantJpa: ChallengeParticipantJpaRepository,
    private val contractJpa: ContractJpaRepository,
) : ChallengeRepository {

    override fun findActiveByUser(userId: Long, statuses: Collection<ChallengeStatus>): List<Challenge> {
        if (statuses.isEmpty()) return emptyList()
        return toDomain(jpa.findActiveByUser(userId, statuses.map { it.name }))
    }

    override fun findRecentlyCompletedByUser(userId: Long, since: LocalDateTime): List<Challenge> =
        toDomain(jpa.findRecentlyCompletedByUser(userId, since))

    override fun findCompletedHistoryByUserInMonth(
        userId: Long,
        monthStart: LocalDate,
        nextMonthStart: LocalDate,
    ): List<Challenge> =
        toDomain(jpa.findCompletedHistoryByUserInMonth(userId, monthStart, nextMonthStart))

    override fun findEarliestArchivedDate(userId: Long): LocalDate? =
        jpa.findEarliestArchivedDate(userId)

    override fun findById(id: Long): Challenge? =
        jpa.findById(id).map { it.toDomain(participantJpa.findAllByChallengeId(id)) }.orElse(null)

    /**
     * 상태 전이 전용 — 잠금 이유는 `ChallengeRepository.findByIdForUpdate` KDoc.
     *
     * 잠금은 `challenges` 행에만 걸린다. 참가자 행은 그 잠금을 쥔 트랜잭션 안에서만 갱신되므로
     * 동시 응답·기권의 직렬화는 그대로다.
     */
    override fun findByIdForUpdate(id: Long): Challenge? =
        jpa.findByIdForUpdate(id)?.toDomain(participantJpa.findAllByChallengeId(id))

    override fun findDueByStatus(statuses: Collection<ChallengeStatus>, now: LocalDateTime): List<Challenge> {
        if (statuses.isEmpty()) return emptyList()
        return toDomain(jpa.findDueByStatus(statuses.map { it.name }, now))
    }

    override fun findReceivedPending(opponentId: Long, now: LocalDateTime): List<Challenge> =
        toDomain(jpa.findReceivedPending(opponentId, now))

    override fun findWaitingByUser(userId: Long, now: LocalDateTime): List<Challenge> =
        toDomain(jpa.findWaitingByUser(userId, now))

    /** 빈 컬렉션 가드는 `findActiveByUser`/`findDueByStatus` 와 같은 자리다 — IN 절에 빈 값을 넘기지 않는다. */
    override fun findPendingReceivedIdsIn(
        opponentId: Long,
        ids: Collection<Long>,
        now: LocalDateTime,
    ): Set<Long> {
        if (ids.isEmpty()) return emptySet()
        return jpa.findPendingReceivedIdsIn(opponentId, ids, now).toSet()
    }

    override fun save(challenge: Challenge): Challenge {
        val saved = jpa.save(ChallengeEntity.fromDomain(challenge))
        return saved.toDomain(syncParticipants(saved.id(), challenge))
    }

    override fun saveAndFlush(challenge: Challenge): Challenge {
        val saved = jpa.saveAndFlush(ChallengeEntity.fromDomain(challenge))
        val participants = syncParticipants(saved.id(), challenge)
        participantJpa.flush()
        return saved.toDomain(participants)
    }

    override fun deleteById(id: Long) {
        participantJpa.deleteAllByChallengeIdIn(listOf(id))
        jpa.deleteById(id)
    }

    /**
     * 회원탈퇴 전용 — 술어는 [deletePendingSentBy] 의 `findPendingIdsSentBy` 와 같다(잠근 집합 = 지울 집합).
     * 참가자는 챌린지 잠금을 쥔 뒤 한 번에 적재한다.
     */
    override fun findPendingSentByForUpdate(userId: Long): List<Challenge> =
        toDomain(jpa.findPendingSentByForUpdate(userId))

    /** 계약서 → 참가자 → 챌린지. 순서와 근거는 `ChallengeRepository.deletePendingSentBy` KDoc. */
    override fun deletePendingSentBy(userId: Long): Int {
        val ids = jpa.findPendingIdsSentBy(userId)
        if (ids.isEmpty()) return 0
        contractJpa.deleteAllByChallengeIdIn(ids)
        participantJpa.deleteAllByChallengeIdIn(ids)
        return jpa.deleteAllByIdIn(ids)
    }

    /**
     * 도메인 참가자를 참가자 행에 반영한다. 없는 사람은 **도메인 순서대로** 만들고(= 행 id 순 = 초대 순),
     * 있는 사람은 **영속 상태의 행을 고친다**(분리 엔티티 merge 로 덮지 않는다).
     * 참가자 구성은 생성 이후 바뀌지 않는다 — 행을 지우는 경로가 없다.
     */
    private fun syncParticipants(challengeId: Long, c: Challenge): List<ChallengeParticipantEntity> {
        val existing = participantJpa.findAllByChallengeId(challengeId).associateBy { it.userId }
        val rows = c.participants.map { p ->
            (existing[p.userId] ?: ChallengeParticipantEntity(challengeId = challengeId, userId = p.userId, role = p.role.name))
                .apply {
                    mission = p.mission
                    signatureData = p.signatureData
                    signedAt = p.signedAt
                    rejected = p.rejected
                    outcome = p.outcome?.name
                    forfeited = p.forfeited
                    payout = p.payout
                }
        }
        return participantJpa.saveAll(rows)
    }

    /** 목록용 — 참가자를 챌린지 id 로 한 번에 적재해 붙인다. 순서는 [entities] 그대로다. */
    private fun toDomain(entities: List<ChallengeEntity>): List<Challenge> {
        if (entities.isEmpty()) return emptyList()
        val participantsById = participantJpa.findAllByChallengeIdIn(entities.map { it.id() })
            .groupBy { it.challengeId }
        return entities.map { it.toDomain(participantsById[it.id()].orEmpty()) }
    }

    private fun ChallengeEntity.id(): Long = id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다")
}
