package com.lwg.challenge.infra.repositoryimpl.challenge

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.challenge.ReceivedChallenge
import com.lwg.challenge.infra.entity.challenge.ChallengeEntity
import com.lwg.challenge.infra.entity.challenge.ChallengeParticipantEntity
import com.lwg.challenge.infra.jpa.challenge.ChallengeJpaRepository
import com.lwg.challenge.infra.jpa.challenge.ChallengeParticipantJpaRepository
import com.lwg.challenge.infra.jpa.contract.ContractJpaRepository
import org.springframework.stereotype.Component
import java.sql.Date
import java.sql.Timestamp
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * `ChallengeRepository` 의 JPA 구현.
 *
 * `findReceivedPending` 만 native query 라 Object[] → 도메인 매핑 책임이 여기에 있다.
 * 컬럼 순서가 `ChallengeJpaRepository.findReceivedPending` 의 SELECT 절과 1:1 로 맞아야 한다
 * (`FriendshipRepositoryImpl` 과 동일한 규약).
 *
 * ## 참가자 행이 여기서 조립·저장된다 (V15, group-challenge-schema)
 *
 * 도메인 [Challenge] 는 ①에서 2인 모양을 유지한다 — `challenges` 행 + 참가자 2행의 **N=2 투영**이다.
 * - 읽기: 챌린지를 뽑은 뒤 참가자를 **한 번에** 적재해 붙인다(목록 N건에 쿼리 +1).
 * - 쓰기: [syncParticipants] 가 영속 상태의 참가자 행을 읽어 **미션·결과·기권만** 바꾼다.
 *   서명 컬럼은 `ContractRepositoryImpl` 몫이라 건드리지 않는다(`ChallengeParticipantEntity` KDoc).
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
     * 기권 전용 — 잠금 이유는 `ChallengeRepository.findByIdForUpdate` KDoc.
     *
     * 잠금은 `challenges` 행에만 걸린다. 참가자 행은 그 잠금을 쥔 트랜잭션 안에서만 갱신되므로
     * 동시 기권의 직렬화는 그대로다.
     */
    override fun findByIdForUpdate(id: Long): Challenge? =
        jpa.findByIdForUpdate(id)?.toDomain(participantJpa.findAllByChallengeId(id))

    override fun findDueByStatus(statuses: Collection<ChallengeStatus>, now: LocalDateTime): List<Challenge> {
        if (statuses.isEmpty()) return emptyList()
        return toDomain(jpa.findDueByStatus(statuses.map { it.name }, now))
    }

    override fun findReceivedPending(opponentId: Long, now: LocalDateTime): List<ReceivedChallenge> {
        return jpa.findReceivedPending(opponentId, now).map { row ->
            // 컬럼 순서: challenge_id, challenger_id, nickname, profile_image_url,
            //            challenger_mission, bet_content, challenge_date, deadline, created_at
            ReceivedChallenge(
                challengeId = (row[0] as Number).toLong(),
                challengerId = (row[1] as Number).toLong(),
                challengerNickname = row[2] as String,
                challengerProfileImageUrl = row[3] as String?,
                challengerMission = row[4] as String,
                betContent = row[5] as String,
                challengeDate = toLocalDate(row[6]),
                deadline = toLocalDateTime(row[7]),
                createdAt = toLocalDateTime(row[8]),
            )
        }
    }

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

    /** 계약서 → 참가자 → 챌린지. 순서와 근거는 `ChallengeRepository.deletePendingSentBy` KDoc. */
    override fun deletePendingSentBy(userId: Long): Int {
        val ids = jpa.findPendingIdsSentBy(userId)
        if (ids.isEmpty()) return 0
        contractJpa.deleteAllByChallengeIdIn(ids)
        participantJpa.deleteAllByChallengeIdIn(ids)
        return jpa.deleteAllByIdIn(ids)
    }

    /**
     * 도메인의 두 사람을 참가자 2행에 반영한다. 신규면 만들고, 있으면 **영속 상태의 행을 고친다**.
     *
     * 결과는 역할 기준 [Challenge.result] 를 [ChallengeVerdict.outcomeFor] 로 각자 관점으로 풀어 쓴다 —
     * V15 의 데이터 이전과 같은 매핑이고, 규칙 사본이 아니다.
     */
    private fun syncParticipants(challengeId: Long, c: Challenge): List<ChallengeParticipantEntity> {
        val existing = participantJpa.findAllByChallengeId(challengeId).associateBy { it.role }
        val challenger = existing[ChallengeParticipantEntity.ROLE_CHALLENGER]
            ?: ChallengeParticipantEntity(
                challengeId = challengeId,
                userId = c.challengerId,
                role = ChallengeParticipantEntity.ROLE_CHALLENGER,
            )
        val opponent = existing[ChallengeParticipantEntity.ROLE_OPPONENT]
            ?: ChallengeParticipantEntity(
                challengeId = challengeId,
                userId = c.opponentId,
                role = ChallengeParticipantEntity.ROLE_OPPONENT,
            )
        challenger.apply {
            mission = c.challengerMission
            outcome = c.result?.let { ChallengeVerdict.outcomeFor(it, isChallenger = true).name }
            forfeited = c.forfeitedBy == userId
        }
        opponent.apply {
            mission = c.opponentMission
            outcome = c.result?.let { ChallengeVerdict.outcomeFor(it, isChallenger = false).name }
            forfeited = c.forfeitedBy == userId
        }
        return participantJpa.saveAll(listOf(challenger, opponent))
    }

    /** 목록용 — 참가자를 챌린지 id 로 한 번에 적재해 붙인다. 순서는 [entities] 그대로다. */
    private fun toDomain(entities: List<ChallengeEntity>): List<Challenge> {
        if (entities.isEmpty()) return emptyList()
        val participantsById = participantJpa.findAllByChallengeIdIn(entities.map { it.id() })
            .groupBy { it.challengeId }
        return entities.map { it.toDomain(participantsById[it.id()].orEmpty()) }
    }

    private fun ChallengeEntity.id(): Long = id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다")

    /** JDBC 드라이버가 `java.sql.Date` 로 줄 수도, 이미 `LocalDate` 로 줄 수도 있어 둘 다 받는다. */
    private fun toLocalDate(value: Any?): LocalDate = when (value) {
        is LocalDate -> value
        is Date -> value.toLocalDate()
        else -> error("기대하지 않은 날짜 타입: ${value?.javaClass}")
    }

    private fun toLocalDateTime(value: Any?): LocalDateTime = when (value) {
        is LocalDateTime -> value
        is Timestamp -> value.toLocalDateTime()
        else -> error("기대하지 않은 시간 타입: ${value?.javaClass}")
    }
}
