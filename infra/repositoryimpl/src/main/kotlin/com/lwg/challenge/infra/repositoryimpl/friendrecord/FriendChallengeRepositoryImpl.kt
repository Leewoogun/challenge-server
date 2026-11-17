package com.lwg.challenge.infra.repositoryimpl.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.friendrecord.CompletedResultCount
import com.lwg.challenge.domain.friendrecord.FriendChallengeRepository
import com.lwg.challenge.infra.entity.challenge.ChallengeEntity
import com.lwg.challenge.infra.jpa.challenge.ChallengeParticipantJpaRepository
import com.lwg.challenge.infra.jpa.friendrecord.FriendChallengeJpaRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component
import java.time.LocalDateTime

@Component
class FriendChallengeRepositoryImpl(
    private val jpa: FriendChallengeJpaRepository,
    private val participantJpa: ChallengeParticipantJpaRepository,
) : FriendChallengeRepository {

    override fun countCompletedResults(me: Long, friendId: Long): List<CompletedResultCount> =
        jpa.countCompletedResults(me, friendId).map { row ->
            // 컬럼 순서: 신청자 user_id, 신청자 outcome, count
            val outcome = row[1] as String?
                ?: error("COMPLETED 인 challenge 의 신청자 outcome 은 null 일 수 없습니다 (challengerId=${row[0]})")
            CompletedResultCount(
                challengerId = (row[0] as Number).toLong(),
                // 🔴 `ChallengeEntity.toDomain` 처럼 모르는 값을 null 로 삼키지 않는다 — 집계에서
                //    조용히 빠지면 불변식이 깨진 채 화면에 나간다.
                // 역할 기준 결과는 저장되지 않는다(V15) — 신청자 관점에서 되돌린다.
                result = ChallengeVerdict.resultOf(Outcome.valueOf(outcome)),
                count = (row[2] as Number).toInt(),
            )
        }

    override fun findOngoing(me: Long, friendId: Long, now: LocalDateTime): List<Challenge> =
        toDomain(jpa.findOngoing(me, friendId, now))

    override fun findCompletedPage(me: Long, friendId: Long, nextChallengeId: Long?, limit: Int): List<Challenge> {
        val pageable = PageRequest.of(0, limit)
        val entities = if (nextChallengeId == null) {
            jpa.findCompletedFirstPage(me, friendId, pageable)
        } else {
            jpa.findCompletedPageFrom(me, friendId, nextChallengeId, pageable)
        }
        return toDomain(entities)
    }

    /** 참가자를 한 번에 적재해 붙인다 — `ChallengeRepositoryImpl` 의 목록 조립과 같다. 순서는 [entities] 그대로. */
    private fun toDomain(entities: List<ChallengeEntity>): List<Challenge> {
        if (entities.isEmpty()) return emptyList()
        val ids = entities.map { it.id ?: error("영속화된 challenge 의 id 는 null 일 수 없습니다") }
        val participantsById = participantJpa.findAllByChallengeIdIn(ids).groupBy { it.challengeId }
        return entities.map { it.toDomain(participantsById[it.id].orEmpty()) }
    }
}
