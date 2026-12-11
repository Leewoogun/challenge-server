package com.lwg.challenge.service.challenge

import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.common.exception.BusinessException
import com.lwg.challenge.domain.friend.Friendship
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.notification.NotificationMessages.GroupNotice
import com.lwg.challenge.domain.notification.NotificationType
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.service.point.FakePointRepository
import com.lwg.challenge.service.point.PointService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime

/**
 * 그룹 챌린지 명령 (group-challenge T-B2) — 생성·수락·거절·지금 시작·목록·알림·계약서 본문.
 *
 * 1:1 회귀는 [ChallengeCommandServiceTest] 가 그대로 지킨다(단언 무변경). 이 파일은 **3명 이상에서만 갈리는 칸**을 본다.
 * 응답 뒤 상태 규칙 자체(표)는 `ChallengeResponsesTest`(domain) 가 전수로 본다 — 여기서는 서비스가 그 규칙대로
 * **저장·계약서·인증 행·알림**을 엮는지를 본다.
 */
class GroupChallengeCommandServiceTest {

    private companion object {
        const val SIG = """{"v":1,"g":1000,"s":[[100,200,110,210]]}"""
        const val TODAY = "2026-07-28"
    }

    // KST 2026-07-28 14:00
    private val clock: Clock = Clock.fixed(Instant.parse("2026-07-28T05:00:00Z"), KstTime.ZONE)

    private val me = 1L
    private val minsu = 2L
    private val jiyeon = 3L
    private val hyunwoo = 4L
    private val soyoung = 5L
    private val dohyun = 6L
    private val notFriend = 9L

    private val challenges = FakeChallengeRepository()
    private val friendships = FakeFriendshipRepository()
    private val users = FakeUserRepository()
    private val verifications = FakeVerificationRepository()
    private val contracts = FakeContractRepository()
    private val events = RecordingEventPublisher()
    private val points = FakePointRepository()

    private fun service(clock: Clock = this.clock) = ChallengeCommandService(
        challengeRepository = challenges,
        friendshipRepository = friendships,
        userRepository = users,
        verificationRepository = verifications,
        contractRepository = contracts,
        clock = clock,
        eventPublisher = events,
        pointService = PointService(points),
    )

    @BeforeEach
    fun seed() {
        listOf(me to "나", minsu to "민수", jiyeon to "지연", hyunwoo to "현우", soyoung to "소영", dohyun to "도현", notFriend to "남남")
            .forEach { (id, name) -> users.put(user(id, name)) }
        listOf(minsu, jiyeon, hyunwoo, soyoung, dohyun).forEachIndexed { i, id ->
            friendships.put(
                Friendship(
                    id = 100L + i,
                    requesterId = me,
                    receiverId = id,
                    status = FriendshipStatus.ACCEPTED,
                    createdAt = LocalDateTime.of(2026, 7, 1, 0, 0),
                    acceptedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
                ),
            )
        }
    }

    private fun create(invitees: List<Long>): Challenge =
        service().create(me, invitees, "운동", "TEXT", "치킨", null, TODAY, SIG)

    private fun stored(id: Long): Challenge = challenges.findById(id)!!

    private fun code(block: () -> Unit): Pair<Int, String?> {
        val e = assertThrows<BusinessException> { block() }
        return e.code to e.message
    }

    // ─── 1. 생성 ─────────────────────────────────────────────────

    @Test
    fun `생성 - 참가자는 신청자 다음 초대 순이고 신청자만 서명돼 있다`() {
        val c = create(listOf(jiyeon, minsu, hyunwoo))

        assertEquals(listOf(me, jiyeon, minsu, hyunwoo), stored(c.id!!).participants.map { it.userId })
        assertEquals(
            listOf(ParticipantResponse.SIGNED, ParticipantResponse.WAITING, ParticipantResponse.WAITING, ParticipantResponse.WAITING),
            stored(c.id!!).participants.map { it.response },
        )
        assertEquals(ChallengeStatus.PENDING, c.status)
    }

    @Test
    fun `생성 - 초대 목록 검증은 빈 목록 → 개수 → 중복 → 본인 순이다`() {
        assertEquals(ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_OPPONENTS_EMPTY, code { create(emptyList()) })
        assertEquals(
            ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_TOO_MANY_OPPONENTS,
            code { create(listOf(minsu, jiyeon, hyunwoo, soyoung, dohyun)) },
        )
        assertEquals(
            ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_DUPLICATE_OPPONENT,
            code { create(listOf(minsu, minsu)) },
        )
        assertEquals(ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_SELF_CHALLENGE, code { create(listOf(minsu, me)) })
        assertTrue(challenges.all().isEmpty(), "거부된 요청은 아무것도 저장하지 않는다")
    }

    @Test
    fun `생성 - 4명까지는 된다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo, soyoung))
        assertEquals(5, stored(c.id!!).participants.size)
    }

    @Test
    fun `생성 - 한 명이라도 신청자와 친구가 아니면 거부된다 (G8)`() {
        assertEquals(
            ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_NOT_FRIEND,
            code { create(listOf(minsu, notFriend)) },
        )
    }

    @Test
    fun `생성 - 한 명이라도 비활성이면 존재를 알리지 않는다`() {
        users.put(user(jiyeon, "지연", UserStatus.DELETED))
        assertEquals(
            ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_OPPONENT_NOT_FOUND,
            code { create(listOf(minsu, jiyeon)) },
        )
    }

    @Test
    fun `생성 - 초대받은 각자에게 그룹 신청 알림이 간다 (G11)`() {
        create(listOf(minsu, jiyeon))

        val sent = events.challengeEvents()
        assertEquals(setOf(minsu, jiyeon), sent.map { it.recipientId }.toSet())
        assertTrue(sent.all { it.type == NotificationType.CHALLENGE_REQUEST && it.actorId == me })
        assertTrue(sent.all { it.group == GroupNotice.Invited(3) }, "n = 나 포함 인원")
    }

    @Test
    fun `생성 - 1대1 신청 알림은 그룹 변형 없이 나간다`() {
        service().create(me, listOf(minsu), "운동", "TEXT", "치킨", null, TODAY, SIG)

        assertEquals(null, events.challengeEvents().single().group, "2명 문구가 바이트 그대로여야 한다")
    }

    // ─── 2. 계약서 본문 (계약 §2.3) ───────────────────────────────

    @Test
    fun `계약서 - 3명 이상은 머리말 나열과 규칙 문장을 넣고 미응답자 미션은 수락 시 기재다`() {
        val c = create(listOf(minsu, jiyeon))
        val content = contracts.findByChallengeId(c.id!!)!!.content

        assertTrue(content.contains(", 나, 민수, 지연은\n"), content)
        assertTrue(content.contains("· 민수의 미션: (수락 시 기재)"), content)
        assertTrue(content.contains(ContractContent.RULE_CONTINUE + "\n서명한 맹세는 무를 수 없다."), content)
    }

    @Test
    fun `계약서 - 수락할 때마다 다시 렌더되고 시작하면 확정된다`() {
        val c = create(listOf(minsu, jiyeon))
        service().accept(minsu, c.id!!, "독서", SIG)

        val partial = contracts.findByChallengeId(c.id!!)!!
        assertTrue(partial.content.contains("· 민수의 미션: 독서"), partial.content)
        assertTrue(partial.content.contains("· 지연의 미션: (수락 시 기재)"), partial.content)
        assertTrue(partial.content.contains(ContractContent.RULE_CONTINUE), partial.content)
        assertFalse(partial.isFinalized)

        service().accept(jiyeon, c.id!!, "물 2L", SIG)
        val done = contracts.findByChallengeId(c.id!!)!!
        assertTrue(done.isFinalized)
        assertTrue(done.content.contains("· 지연의 미션: 물 2L"), done.content)
    }

    @Test
    fun `계약서 - 거절한 사람은 본문에서 빠지고 2명이 남으면 2명 머리말이지만 규칙 문장은 남는다`() {
        val c = create(listOf(minsu, jiyeon))
        service().reject(jiyeon, c.id!!)

        val content = contracts.findByChallengeId(c.id!!)!!.content
        assertTrue(content.contains(", 나와 민수는\n"), content)
        assertFalse(content.contains("지연"), content)
        assertTrue(content.contains(ContractContent.RULE_CONTINUE), "서명한 사람이 동의한 규칙이다 — 남는다\n$content")
    }

    // ─── 3. 수락 → 자동 시작 ──────────────────────────────────────

    @Test
    fun `수락 - 대기자가 남으면 PENDING 이고 인증 행이 없다`() {
        val c = create(listOf(minsu, jiyeon))

        val after = service().accept(minsu, c.id!!, "독서", SIG)

        assertEquals(ChallengeStatus.PENDING, after.status)
        assertTrue(verifications.all().isEmpty())
        assertEquals(ParticipantResponse.SIGNED, stored(c.id!!).participantOf(minsu)!!.response)
    }

    @Test
    fun `수락 - 마지막 응답이면 그 자리에서 시작하고 서명자 전원의 인증 행이 생긴다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo))
        service().accept(minsu, c.id!!, "독서", SIG)
        service().reject(hyunwoo, c.id!!)

        val after = service().accept(jiyeon, c.id!!, "물", SIG)

        assertEquals(ChallengeStatus.IN_PROGRESS, after.status)
        assertEquals(
            setOf(me, minsu, jiyeon),
            verifications.all().filter { it.challengeId == c.id }.map { it.userId }.toSet(),
            "거절자는 인증 행이 없다 — 당사자가 아니다",
        )
        assertTrue(verifications.all().all { it.status == VerificationStatus.PENDING })
    }

    @Test
    fun `수락 - 이미 서명한 사람은 다시 수락할 수 없고 거절한 사람도 수락할 수 없다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo))
        service().accept(minsu, c.id!!, "독서", SIG)
        service().reject(jiyeon, c.id!!)

        assertEquals(
            ResponseCode.ONE_BUTTON_DIALOG_ERROR to ChallengeCommandService.MSG_ALREADY_OATHED,
            code { service().accept(minsu, c.id!!, "다시", SIG) },
        )
        assertEquals(
            ResponseCode.ONE_BUTTON_DIALOG_ERROR to ChallengeCommandService.MSG_ALREADY_HANDLED,
            code { service().accept(jiyeon, c.id!!, "다시", SIG) },
        )
        assertEquals(
            ResponseCode.ONE_BUTTON_DIALOG_ERROR to ChallengeCommandService.MSG_ALREADY_OATHED,
            code { service().reject(minsu, c.id!!) },
            "서명한 맹세는 무를 수 없다 — 거절도 안 된다",
        )
    }

    @Test
    fun `수락 - 신청자는 자기 도전장을 수락할 수 없다`() {
        val c = create(listOf(minsu, jiyeon))
        assertEquals(
            ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_NOT_MY_RECEIVED,
            code { service().accept(me, c.id!!, "x", SIG) },
        )
    }

    @Test
    fun `수락 알림 - 행동한 사람과 거절자를 뺀 나머지 전원이고 시작 여부로 문구가 갈린다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo))
        service().reject(hyunwoo, c.id!!)
        events.clear()

        service().accept(minsu, c.id!!, "독서", SIG)
        val waiting = events.challengeEvents()
        assertEquals(setOf(me, jiyeon), waiting.map { it.recipientId }.toSet(), "대기자 포함 · 거절자·본인 제외 (G11)")
        assertTrue(waiting.all { it.type == NotificationType.CHALLENGE_ACCEPTED && it.group == GroupNotice.SignedWaiting })

        events.clear()
        service().accept(jiyeon, c.id!!, "물", SIG)
        val started = events.challengeEvents()
        assertEquals(setOf(me, minsu), started.map { it.recipientId }.toSet())
        assertTrue(started.all { it.group == GroupNotice.ResponseStarted(3) })
    }

    // ─── 4. 거절 ─────────────────────────────────────────────────

    @Test
    fun `거절 - G29 3명에서 한 명이 거절해도 대기자가 남으면 파기되지 않고 계속 PENDING 이다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo))
        service().accept(minsu, c.id!!, "독서", SIG)
        events.clear()

        val after = service().reject(jiyeon, c.id!!)

        assertEquals(ChallengeStatus.PENDING, after.status)
        assertEquals(setOf(me, minsu, hyunwoo), events.challengeEvents().map { it.recipientId }.toSet())
        assertTrue(
            events.challengeEvents().all { it.type == NotificationType.CHALLENGE_REJECTED && it.group == null },
            "G29 — 파기 문구(RejectedCanceled)는 만들지 않는다",
        )
        assertTrue(verifications.all().isEmpty())
    }

    @Test
    fun `거절 - G29 신청자 빼고 전원 거절로 파기돼도 파기 문구(RejectedCanceled)는 나가지 않는다`() {
        val c = create(listOf(minsu, jiyeon))
        service().reject(minsu, c.id!!)
        events.clear()

        val after = service().reject(jiyeon, c.id!!)

        assertEquals(ChallengeStatus.REJECTED, after.status)
        assertEquals(setOf(me), events.challengeEvents().map { it.recipientId }.toSet())
        assertTrue(events.challengeEvents().none { it.group == GroupNotice.RejectedCanceled })
        assertTrue(events.challengeEvents().all { it.type == NotificationType.CHALLENGE_REJECTED && it.group == null })
    }

    @Test
    fun `거절 - 1대1 거절은 현행대로 파기(REJECTED)다`() {
        val c = service().create(me, listOf(minsu), "운동", "TEXT", "치킨", null, TODAY, SIG)
        events.clear()

        val after = service().reject(minsu, c.id!!)

        assertEquals(ChallengeStatus.REJECTED, after.status)
        assertEquals(null, events.challengeEvents().single().group, "2명 문구 그대로")
    }

    @Test
    fun `거절 - 대기자가 남으면 나만 빠진다`() {
        val c = create(listOf(minsu, jiyeon))
        events.clear()

        val after = service().reject(minsu, c.id!!)

        assertEquals(ChallengeStatus.PENDING, after.status)
        assertEquals(ParticipantResponse.REJECTED, stored(c.id!!).participantOf(minsu)!!.response)
        assertTrue(events.challengeEvents().all { it.group == null }, "나만 빠짐 — 2명 문구(도망쳤습니다) 그대로")
    }

    @Test
    fun `거절 - 내 거절이 마지막 응답이고 서명 2명 이상이면 남은 서명자로 시작한다`() {
        val c = create(listOf(minsu, jiyeon))
        service().accept(minsu, c.id!!, "독서", SIG)

        val after = service().reject(jiyeon, c.id!!)

        assertEquals(ChallengeStatus.IN_PROGRESS, after.status)
        assertTrue(contracts.findByChallengeId(c.id!!)!!.isFinalized)
        assertEquals(setOf(me, minsu), verifications.all().map { it.userId }.toSet())
    }

    @Test
    fun `거절 - 신청자 빼고 전원 거절하면 파기된다`() {
        val c = create(listOf(minsu, jiyeon))
        service().reject(minsu, c.id!!)

        val after = service().reject(jiyeon, c.id!!)

        assertEquals(ChallengeStatus.REJECTED, after.status)
        assertFalse(contracts.findByChallengeId(c.id!!)!!.isFinalized)
    }

    // ─── 5. 지금 시작 (G9) ───────────────────────────────────────

    @Test
    fun `지금 시작 - 대기자는 거절 처리되고 서명자로 시작하며 알림이 둘로 갈린다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo))
        service().accept(minsu, c.id!!, "독서", SIG)
        events.clear()

        val after = service().startNow(me, c.id!!)

        assertEquals(ChallengeStatus.IN_PROGRESS, after.status)
        assertEquals(
            listOf(ParticipantResponse.SIGNED, ParticipantResponse.SIGNED, ParticipantResponse.REJECTED, ParticipantResponse.REJECTED),
            stored(c.id!!).participants.map { it.response },
        )
        assertEquals(setOf(me, minsu), verifications.all().map { it.userId }.toSet())
        val contract = contracts.findByChallengeId(c.id!!)!!
        assertTrue(contract.isFinalized)
        assertTrue(contract.content.contains(", 나와 민수는\n"), "빠진 사람은 최종본에서 지워진다\n${contract.content}")

        val sent = events.challengeEvents()
        assertTrue(sent.all { it.type == NotificationType.CHALLENGE_STARTED && it.actorId == me })
        assertEquals(GroupNotice.StartedJoined(2), sent.single { it.recipientId == minsu }.group)
        assertEquals(setOf(jiyeon, hyunwoo), sent.filter { it.group == GroupNotice.StartedExcluded }.map { it.recipientId }.toSet())
    }

    @Test
    fun `지금 시작 - 권한 상태 마감 조건 순으로 거부된다`() {
        val c = create(listOf(minsu, jiyeon))
        service().accept(minsu, c.id!!, "독서", SIG)

        assertEquals(ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_NOT_MINE, code { service().startNow(notFriend, c.id!!) })
        assertEquals(ResponseCode.SNACKBAR_ERROR to ChallengeCommandService.MSG_NOT_CHALLENGER, code { service().startNow(minsu, c.id!!) })
        val afterDeadline = Clock.fixed(Instant.parse("2026-07-28T15:00:01Z"), KstTime.ZONE)
        assertEquals(
            ResponseCode.ONE_BUTTON_DIALOG_ERROR to ChallengeCommandService.MSG_EXPIRED,
            code { service(afterDeadline).startNow(me, c.id!!) },
        )
        assertEquals(ResponseCode.ONE_BUTTON_DIALOG_ERROR to ChallengeCommandService.MSG_NOT_FOUND, code { service().startNow(me, 999L) })
    }

    @Test
    fun `지금 시작 - 서명 2명 미만이면 시작할 수 없다`() {
        val alone = create(listOf(minsu, jiyeon))
        assertEquals(
            ResponseCode.ONE_BUTTON_DIALOG_ERROR to ChallengeCommandService.MSG_CANNOT_START_NOW,
            code { service().startNow(me, alone.id!!) },
            "G23① — 신청자 포함 서명 2명이 최소다",
        )
        assertEquals(ChallengeStatus.PENDING, stored(alone.id!!).status, "거부된 요청은 상태를 바꾸지 않는다")
    }

    @Test
    fun `지금 시작 - 이미 시작된 챌린지는 이미 처리됨이다`() {
        val c = create(listOf(minsu, jiyeon))
        service().accept(minsu, c.id!!, "독서", SIG)
        service().accept(jiyeon, c.id!!, "물", SIG)

        assertEquals(
            ResponseCode.ONE_BUTTON_DIALOG_ERROR to ChallengeCommandService.MSG_ALREADY_HANDLED,
            code { service().startNow(me, c.id!!) },
        )
    }

    // ─── 6. 목록 ─────────────────────────────────────────────────

    @Test
    fun `받은 도전장 - 내가 대기 중인 것만, 다른 초대자는 거절자 빼고 응답과 함께 나간다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo))
        service().accept(minsu, c.id!!, "독서", SIG)
        service().reject(hyunwoo, c.id!!)

        val received = service().listReceived(jiyeon).single()
        assertEquals(me, received.challenger.userId)
        assertEquals(3, received.participantCount, "나 포함 · 거절자 제외")
        assertEquals(listOf(minsu to ParticipantResponse.SIGNED), received.members.map { it.person.userId to it.response })

        assertTrue(service().listReceived(minsu).isEmpty(), "서명하면 받은 도전장에서 빠진다")
        assertTrue(service().listReceived(hyunwoo).isEmpty(), "거절하면 받은 도전장에서 빠진다")
    }

    @Test
    fun `시작 대기 - 서명한 사람에게 보이고 나를 뺀 전원이 신청자부터 나온다`() {
        val c = create(listOf(minsu, jiyeon, hyunwoo))
        service().accept(minsu, c.id!!, "독서", SIG)
        service().reject(hyunwoo, c.id!!)

        val mine = service().listWaiting(me).single()
        assertTrue(mine.sentByMe)
        assertTrue(mine.canStartNow)
        assertEquals(listOf(minsu, jiyeon, hyunwoo), mine.members.map { it.person.userId })
        assertEquals(
            listOf(ParticipantResponse.SIGNED, ParticipantResponse.WAITING, ParticipantResponse.REJECTED),
            mine.members.map { it.response },
        )

        val theirs = service().listWaiting(minsu).single()
        assertFalse(theirs.sentByMe)
        assertFalse(theirs.canStartNow, "신청자만 지금 시작할 수 있다")
        assertEquals(me, theirs.members.first().person.userId)
        assertTrue(theirs.members.first().isChallenger)
        assertEquals("독서", theirs.myMission)

        assertTrue(service().listWaiting(jiyeon).isEmpty(), "아직 응답 안 한 사람에겐 받은 도전장이다")
    }

    @Test
    fun `시작 대기 - 1대1 보낸 도전장도 수락 전까지 보이고 수락되면 빠진다 (G20)`() {
        val c = service().create(me, listOf(minsu), "운동", "TEXT", "치킨", null, TODAY, SIG)

        val waiting = service().listWaiting(me).single()
        assertEquals(c.id, waiting.challengeId)
        assertFalse(waiting.canStartNow, "2명 챌린지에는 지금 시작이 없다")

        service().accept(minsu, c.id!!, "독서", SIG)
        assertTrue(service().listWaiting(me).isEmpty())
    }

    @Test
    fun `시작 대기 - 마감이 지나면 빠진다 (lazy expiry)`() {
        create(listOf(minsu, jiyeon))
        val afterDeadline = Clock.fixed(Instant.parse("2026-07-28T15:00:01Z"), KstTime.ZONE)

        assertTrue(service(afterDeadline).listWaiting(me).isEmpty())
    }

    // ─── fixtures ────────────────────────────────────────────────

    private fun user(id: Long, nickname: String, status: UserStatus = UserStatus.ACTIVE) = User(
        id = id,
        kakaoId = id,
        nickname = nickname,
        profileImageUrl = null,
        phoneNumber = null,
        phoneVerified = false,
        fcmToken = null,
        status = status,
        createdAt = LocalDateTime.of(2026, 7, 1, 0, 0),
        updatedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
    )
}
