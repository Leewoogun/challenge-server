package com.lwg.challenge.service.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeResult
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.friend.Friend
import com.lwg.challenge.domain.friend.FriendRequest
import com.lwg.challenge.domain.friend.Friendship
import com.lwg.challenge.domain.friend.FriendshipRepository
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.friend.UserSearchResult
import com.lwg.challenge.domain.friendrecord.CompletedResultCount
import com.lwg.challenge.domain.friendrecord.FriendChallengeRepository
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserRepository
import com.lwg.challenge.domain.user.UserStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 친구 전적 서비스 — 스코어 투영·접근 규칙·커서 페이지 (friend-record T-B3).
 *
 * 🔴 이 파일의 저장소는 fake 라 **JPQL 을 증명하지 않는다** — 쿼리(양방향 술어·`id DESC`·포함 경계·
 * lazy expiry)는 `FriendRecordIntegrationTest` 가 실제 Postgres 로 고정한다. 여기서 고정하는 것은
 * 서비스의 몫: 집계 행을 **두 관점으로 `outcomeFor` 에 넣는 투영**, 접근 거부, 끝 신호 산출.
 */
class FriendRecordServiceTest {

    private val me = 1L
    private val friend = 2L
    private val stranger = 3L

    private val now: LocalDateTime = LocalDateTime.of(2026, 11, 16, 12, 0)
    private val clock: Clock = Clock.fixed(now.atZone(KST).toInstant(), KST)

    private val users = FakeUsers()
    private val friendships = FakeFriendships()
    private val challenges = FakeFriendChallenges()
    private val service = FriendRecordService(users, friendships, challenges, clock)

    init {
        users.put(user(me, "나"))
        users.put(user(friend, "수아"))
        users.put(user(stranger, "모르는 사람"))
        friendships.accepted(friend, me)
    }

    // ─── 스코어 — 두 방향 · 4값 ────────────────────────────────────

    @Test
    fun `스코어 - 내가 건 것과 친구가 건 것이 모두 내 관점으로 집계된다`() {
        // 내가 challenger
        completed(challenger = me, opponent = friend, result = ChallengeResult.CHALLENGER_WIN) // 내 승
        completed(challenger = me, opponent = friend, result = ChallengeResult.OPPONENT_WIN) // 친구 승
        // 친구가 challenger — 역할 기준 값이 같아도 내 관점은 반대다
        completed(challenger = friend, opponent = me, result = ChallengeResult.CHALLENGER_WIN) // 친구 승
        completed(challenger = friend, opponent = me, result = ChallengeResult.OPPONENT_WIN) // 내 승
        completed(challenger = friend, opponent = me, result = ChallengeResult.OPPONENT_WIN) // 내 승
        completed(challenger = friend, opponent = me, result = ChallengeResult.DRAW)
        completed(challenger = me, opponent = friend, result = ChallengeResult.BOTH_LOSE)
        completed(challenger = friend, opponent = me, result = ChallengeResult.BOTH_LOSE)

        val score = service.getRecord(me, friend).score

        assertEquals(FriendScore(myWins = 3, friendWins = 2, draws = 1, bothLose = 2), score)
    }

    @Test
    fun `스코어 - BOTH_LOSE 는 친구 승에 들어가지 않는다 (D3)`() {
        completed(challenger = me, opponent = friend, result = ChallengeResult.BOTH_LOSE)

        val score = service.getRecord(me, friend).score

        assertEquals(0, score.friendWins, "BOTH_LOSE 는 내 패이지만 친구 승이 아니다")
        assertEquals(1, score.bothLose)
    }

    @Test
    fun `스코어 - 친구 관점으로 부르면 승패가 정확히 뒤집히고 무 둘다패배는 그대로다`() {
        friendships.accepted(me, friend)
        completed(challenger = me, opponent = friend, result = ChallengeResult.CHALLENGER_WIN)
        completed(challenger = friend, opponent = me, result = ChallengeResult.CHALLENGER_WIN)
        completed(challenger = friend, opponent = me, result = ChallengeResult.CHALLENGER_WIN)
        completed(challenger = me, opponent = friend, result = ChallengeResult.DRAW)
        completed(challenger = friend, opponent = me, result = ChallengeResult.BOTH_LOSE)

        val mine = service.getRecord(me, friend).score
        val theirs = service.getRecord(friend, me).score

        assertEquals(mine.myWins, theirs.friendWins)
        assertEquals(mine.friendWins, theirs.myWins)
        assertEquals(mine.draws, theirs.draws)
        assertEquals(mine.bothLose, theirs.bothLose)
    }

    @Test
    fun `스코어 - 기록이 없으면 4값 모두 0`() {
        assertEquals(FriendScore(0, 0, 0, 0), service.getRecord(me, friend).score)
    }

    // ─── 🔴 불변식 — 4값 합 == 목록 전체 건수 ───────────────────────

    @Test
    fun `불변식 - 스코어 4값의 합은 목록을 끝까지 넘긴 전체 건수와 같다`() {
        ChallengeResult.entries.forEach { result ->
            completed(challenger = me, opponent = friend, result = result)
            completed(challenger = friend, opponent = me, result = result)
        }
        completed(challenger = friend, opponent = me, result = ChallengeResult.OPPONENT_WIN)

        val score = service.getRecord(me, friend).score
        val listed = drainAll(size = 3)

        assertEquals(9, listed.size)
        assertEquals(
            listed.size,
            score.myWins + score.friendWins + score.draws + score.bothLose,
            "스코어와 목록이 다른 수를 말한다 — 어느 결과값이 4칸 어디에도 안 세어졌거나 두 번 세어졌다",
        )
    }

    // ─── 접근 규칙 — 한 문구 705 ──────────────────────────────────

    @Test
    fun `접근 - 없는 사용자 친구 아님 나 자신 정지 탈퇴가 모두 같은 705 문구다`() {
        users.put(user(4L, "정지", UserStatus.SUSPENDED))
        friendships.accepted(me, 4L)
        users.put(user(5L, "탈퇴", UserStatus.DELETED))
        friendships.accepted(me, 5L)
        friendships.add(me, 6L, FriendshipStatus.PENDING)
        users.put(user(6L, "요청중"))

        listOf(999L, stranger, me, 4L, 5L, 6L).forEach { target ->
            val onRecord = assertThrows<OneButtonDialogException> { service.getRecord(me, target) }
            val onList = assertThrows<OneButtonDialogException> { service.getChallenges(me, target, null, 20) }
            assertEquals(FriendRecordService.MSG_FRIEND_NOT_FOUND, onRecord.message, "target=$target")
            assertEquals(FriendRecordService.MSG_FRIEND_NOT_FOUND, onList.message, "target=$target")
        }
    }

    @Test
    fun `접근 - 친구 관계는 어느 방향으로 맺었든 통과한다`() {
        // init 은 friend→me 방향이다. me→stranger 방향도 통과해야 한다.
        friendships.accepted(me, stranger)

        assertEquals("모르는 사람", service.getRecord(me, stranger).friend.nickname)
        assertEquals("수아", service.getRecord(me, friend).friend.nickname)
    }

    // ─── 진행 중 — 방향과 미션 ────────────────────────────────────

    @Test
    fun `진행 중 - 받은 PENDING 은 sentByMe false 에 내 미션 null, 보낸 PENDING 은 친구 미션 null`() {
        val received = challenges.add(
            challenge(challenger = friend, opponent = me, status = ChallengeStatus.PENDING, opponentMission = null),
        )
        val sent = challenges.add(
            challenge(
                challenger = me,
                opponent = friend,
                status = ChallengeStatus.PENDING,
                challengerMission = "내 미션",
                opponentMission = null,
            ),
        )

        val ongoing = service.getRecord(me, friend).ongoing.associateBy { it.challengeId }

        with(ongoing.getValue(received)) {
            assertFalse(sentByMe)
            assertNull(myMission)
            assertEquals("친구 미션", friendMission)
        }
        with(ongoing.getValue(sent)) {
            assertTrue(sentByMe)
            assertEquals("내 미션", myMission)
            assertNull(friendMission)
        }
    }

    @Test
    fun `진행 중 - 저장소에 넘기는 기준 시각은 주입된 Clock 이다`() {
        service.getRecord(me, friend)

        assertEquals(now, challenges.lastOngoingNow)
    }

    // ─── 커서 — 끝 신호 ───────────────────────────────────────────

    @Test
    fun `커서 - nextChallengeId 는 다음 페이지 첫 항목의 id 이고 이번 페이지 마지막 id 가 아니다`() {
        val ids = (1..5).map { completed(challenger = me, opponent = friend, result = ChallengeResult.DRAW) }

        val first = service.getChallenges(me, friend, nextChallengeId = null, size = 2)

        assertEquals(listOf(ids[4], ids[3]), first.challenges.map { it.challengeId })
        assertEquals(ids[2], first.nextChallengeId)
        assertFalse(first.isPageEnd)
    }

    @Test
    fun `커서 - isPageEnd 와 nextChallengeId null 은 모든 페이지에서 같은 말을 한다`() {
        repeat(5) { completed(challenger = me, opponent = friend, result = ChallengeResult.DRAW) }

        var next: Long? = null
        var pages = 0
        do {
            val page = service.getChallenges(me, friend, next, size = 2)
            assertEquals(page.nextChallengeId == null, page.isPageEnd, "page=$pages")
            next = page.nextChallengeId
            pages++
        } while (!page.isPageEnd)

        assertEquals(3, pages)
    }

    @Test
    fun `커서 - 정확히 size 건이면 한 페이지로 끝난다 (빈 다음 페이지를 만들지 않는다)`() {
        repeat(2) { completed(challenger = me, opponent = friend, result = ChallengeResult.DRAW) }

        val page = service.getChallenges(me, friend, null, size = 2)

        assertEquals(2, page.challenges.size)
        assertTrue(page.isPageEnd)
        assertNull(page.nextChallengeId)
    }

    @Test
    fun `카드 - 친구가 건 챌린지도 내 관점 미션과 결과로 나간다`() {
        challenges.add(
            challenge(
                challenger = friend,
                opponent = me,
                status = ChallengeStatus.COMPLETED,
                result = ChallengeResult.CHALLENGER_WIN,
                challengerMission = "친구 미션",
                opponentMission = "내 미션",
            ),
        )

        val card = service.getChallenges(me, friend, null, 20).challenges.single()

        assertEquals("내 미션", card.myMission)
        assertEquals("친구 미션", card.friendMission)
        assertEquals(Outcome.LOSE, card.myResult)
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun drainAll(size: Int): List<FriendChallengeView> {
        val out = mutableListOf<FriendChallengeView>()
        var next: Long? = null
        do {
            val page = service.getChallenges(me, friend, next, size)
            out += page.challenges
            next = page.nextChallengeId
        } while (!page.isPageEnd)
        return out
    }

    private fun completed(challenger: Long, opponent: Long, result: ChallengeResult): Long =
        challenges.add(challenge(challenger, opponent, ChallengeStatus.COMPLETED, result = result))

    private fun challenge(
        challenger: Long,
        opponent: Long,
        status: ChallengeStatus,
        result: ChallengeResult? = null,
        challengerMission: String = "친구 미션",
        opponentMission: String? = "상대 미션",
    ): Challenge {
        val date = LocalDate.of(2026, 11, 20)
        return Challenge(
            id = null,
            challengerId = challenger,
            opponentId = opponent,
            challengerMission = challengerMission,
            opponentMission = opponentMission,
            betContent = "커피",
            challengeDate = date,
            deadline = date.plusDays(1).atStartOfDay(),
            status = status,
            result = result,
            createdAt = now,
            completedAt = if (status == ChallengeStatus.COMPLETED) now else null,
            forfeitedBy = null,
        )
    }

    private fun user(id: Long, nickname: String, status: UserStatus = UserStatus.ACTIVE) = User(
        id = id,
        kakaoId = id,
        nickname = nickname,
        profileImageUrl = null,
        phoneNumber = null,
        phoneVerified = false,
        fcmToken = null,
        status = status,
        createdAt = now,
        updatedAt = now,
    )

    // ─── fakes ───────────────────────────────────────────────────

    /** 두 사람 술어·정렬은 JPQL 의 사본이다 — 그 정확성은 통합 테스트가 증명한다. */
    private class FakeFriendChallenges : FriendChallengeRepository {
        private val store = mutableListOf<Challenge>()
        private var seq = 0L
        var lastOngoingNow: LocalDateTime? = null
            private set

        fun add(c: Challenge): Long {
            val id = ++seq
            store += c.copy(id = id)
            return id
        }

        private fun between(me: Long, friendId: Long) = store.filter {
            (it.challengerId == me && it.opponentId == friendId) || (it.challengerId == friendId && it.opponentId == me)
        }

        override fun countCompletedResults(me: Long, friendId: Long): List<CompletedResultCount> =
            between(me, friendId)
                .filter { it.status == ChallengeStatus.COMPLETED }
                .groupBy { it.challengerId to it.result!! }
                .map { (key, rows) -> CompletedResultCount(key.first, key.second, rows.size) }

        override fun findOngoing(me: Long, friendId: Long, now: LocalDateTime): List<Challenge> {
            lastOngoingNow = now
            return between(me, friendId).filter {
                it.status == ChallengeStatus.IN_PROGRESS || (it.status == ChallengeStatus.PENDING && it.deadline > now)
            }
        }

        override fun findCompletedPage(me: Long, friendId: Long, nextChallengeId: Long?, limit: Int): List<Challenge> =
            between(me, friendId)
                .filter { it.status == ChallengeStatus.COMPLETED }
                .filter { nextChallengeId == null || it.id!! <= nextChallengeId }
                .sortedByDescending { it.id }
                .take(limit)
    }

    private class FakeUsers : UserRepository {
        private val store = LinkedHashMap<Long, User>()

        fun put(u: User) {
            store[u.id!!] = u
        }

        override fun findById(id: Long): User? = store[id]

        override fun findByKakaoId(kakaoId: Long): User? = error("친구 전적이 카카오 조회를 했다")

        override fun findAllByIds(ids: Collection<Long>): Map<Long, User> = error("친구 전적이 일괄 조회를 했다")

        override fun save(user: User): User = error("조회 전용 서비스가 저장을 시도했다")

        override fun updateRefreshTokenHash(userId: Long, hash: String?, issuedAt: LocalDateTime?) =
            error("조회 전용 서비스가 토큰을 건드리려 했다")

        override fun clearFcmTokenOwnedByOthers(fcmToken: String, exceptUserId: Long): Int =
            error("조회 전용 서비스가 FCM 토큰을 건드리려 했다")

        override fun updateFcmToken(userId: Long, fcmToken: String?): Int =
            error("조회 전용 서비스가 FCM 토큰을 건드리려 했다")

        override fun anonymizeForWithdrawal(userId: Long, anonymizedNickname: String, now: LocalDateTime): Int =
            error("조회 전용 서비스가 익명화를 시도했다")
    }

    private class FakeFriendships : FriendshipRepository {
        private val store = mutableListOf<Friendship>()

        fun accepted(requester: Long, receiver: Long) = add(requester, receiver, FriendshipStatus.ACCEPTED)

        fun add(requester: Long, receiver: Long, status: FriendshipStatus) {
            val t = LocalDateTime.of(2026, 1, 1, 0, 0)
            store += Friendship(
                id = store.size + 1L,
                requesterId = requester,
                receiverId = receiver,
                status = status,
                createdAt = t,
                acceptedAt = if (status == FriendshipStatus.ACCEPTED) t else null,
            )
        }

        override fun findBetween(userA: Long, userB: Long): List<Friendship> = store.filter {
            (it.requesterId == userA && it.receiverId == userB) || (it.requesterId == userB && it.receiverId == userA)
        }

        override fun searchByNickname(me: Long, escapedPattern: String): List<UserSearchResult> = error("미사용")

        override fun findById(id: Long): Friendship? = error("미사용")

        override fun findFriendsOf(me: Long): List<Friend> = error("미사용")

        override fun findReceivedRequestsOf(me: Long): List<FriendRequest> = error("미사용")

        override fun save(friendship: Friendship): Friendship = error("조회 전용 서비스가 저장을 시도했다")

        override fun saveAndFlush(friendship: Friendship): Friendship = error("조회 전용 서비스가 저장을 시도했다")

        override fun deleteById(id: Long) = error("조회 전용 서비스가 삭제를 시도했다")

        override fun deleteAllByUserId(userId: Long): Int = error("조회 전용 서비스가 삭제를 시도했다")
    }

    private companion object {
        val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
