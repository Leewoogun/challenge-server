package com.lwg.challenge.infra.repositoryimpl.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeResult
import com.lwg.challenge.domain.friendrecord.CompletedResultCount
import com.lwg.challenge.domain.friendrecord.FriendChallengeRepository
import com.lwg.challenge.infra.jpa.friendrecord.FriendChallengeJpaRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component
import java.time.LocalDateTime

@Component
class FriendChallengeRepositoryImpl(
    private val jpa: FriendChallengeJpaRepository,
) : FriendChallengeRepository {

    override fun countCompletedResults(me: Long, friendId: Long): List<CompletedResultCount> =
        jpa.countCompletedResults(me, friendId).map { row ->
            // 컬럼 순서: challenger_id, result, count
            val result = row[1] as String?
                ?: error("COMPLETED 인 challenge 의 result 는 null 일 수 없습니다 (challengerId=${row[0]})")
            CompletedResultCount(
                challengerId = (row[0] as Number).toLong(),
                // 🔴 `ChallengeEntity.toDomain` 처럼 모르는 값을 null 로 삼키지 않는다 — 집계에서
                //    조용히 빠지면 불변식이 깨진 채 화면에 나간다.
                result = ChallengeResult.valueOf(result),
                count = (row[2] as Number).toInt(),
            )
        }

    override fun findOngoing(me: Long, friendId: Long, now: LocalDateTime): List<Challenge> =
        jpa.findOngoing(me, friendId, now).map { it.toDomain() }

    override fun findCompletedPage(me: Long, friendId: Long, nextChallengeId: Long?, limit: Int): List<Challenge> {
        val pageable = PageRequest.of(0, limit)
        val entities = if (nextChallengeId == null) {
            jpa.findCompletedFirstPage(me, friendId, pageable)
        } else {
            jpa.findCompletedPageFrom(me, friendId, nextChallengeId, pageable)
        }
        return entities.map { it.toDomain() }
    }
}
