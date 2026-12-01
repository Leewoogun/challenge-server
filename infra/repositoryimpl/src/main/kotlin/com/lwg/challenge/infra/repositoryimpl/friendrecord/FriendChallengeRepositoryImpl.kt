package com.lwg.challenge.infra.repositoryimpl.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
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

    override fun findAllCompleted(me: Long, friendId: Long): List<Challenge> =
        toDomain(jpa.findAllCompleted(me, friendId))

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
