package com.lwg.challenge.service.challenge

import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.common.exception.BusinessException
import com.lwg.challenge.domain.friend.Friendship
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_BET_POINT_INVALID
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_DUPLICATE_OPPONENT
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_NOT_FRIEND
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_OPPONENTS_EMPTY
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_OPPONENT_NOT_FOUND
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_SELF_CHALLENGE
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_TOO_MANY_OPPONENTS
import com.lwg.challenge.service.point.FakePointRepository
import com.lwg.challenge.service.point.PointService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime

/**
 * notification-landing N7 — 걸 수 있는지 조회(§1) + 생성 시 초대자 잔액 검증(§2).
 *
 * 조회와 생성이 **같은 검사·같은 문구·같은 순서**를 쓰는지, 잔액 숫자 없이 불리언만 나가는지, 생성에서 초대자 부족이면
 * 아무것도 쓰이지 않는지를 본다.
 */
class BetEligibilityServiceTest {

    private companion object {
        const val SIG = """{"v":1,"g":1000,"s":[[100,200,110,210]]}"""
        const val TODAY = "2026-07-28"
        const val BET = 10_000L
        const val M = 1_000_000L
    }

    private val clock: Clock = Clock.fixed(Instant.parse("2026-07-28T05:00:00Z"), KstTime.ZONE)

    private val me = 1L
    private val minsu = 2L
    private val jiyeon = 3L
    private val soyoung = 4L
    private val hyunwoo = 5L
    private val notFriend = 9L
    private val suspended = 10L
    private val ghost = 99L

    private val challenges = FakeChallengeRepository()
    private val friendships = FakeFriendshipRepository()
    private val users = FakeUserRepository()
    private val verifications = FakeVerificationRepository()
    private val contracts = FakeContractRepository()
    private val events = RecordingEventPublisher()
    private val points = FakePointRepository()

    private val service = ChallengeCommandService(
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
        listOf(me to "나", minsu to "민수", jiyeon to "지연", soyoung to "소영", hyunwoo to "현우", notFriend to "남남")
            .forEach { (id, name) -> users.put(user(id, name)) }
        users.put(user(suspended, "정지", UserStatus.SUSPENDED))
        listOf(minsu, jiyeon, soyoung, hyunwoo, suspended).forEachIndexed { i, id ->
            friendships.put(
                Friendship(
                    id = 100L + i, requesterId = me, receiverId = id, status = FriendshipStatus.ACCEPTED,
                    createdAt = LocalDateTime.of(2026, 7, 1, 0, 0), acceptedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
                ),
            )
        }
        listOf(me, minsu, jiyeon, soyoung, hyunwoo, notFriend, suspended).forEach { points.setBalance(it, M) }
        // point-ledger L14 — POINT 3명 이상은 초대자끼리도 친구여야 한다. 이 클래스의 그룹 POINT 시나리오(L14 이전 작성)가
        //    뜻을 유지하도록 초대자끼리도 서로 친구로 둔다. L14 거부 자체는 BetEligibilityServiceTest·E2E S14 가 본다.
        val mutual = listOf(minsu, jiyeon, soyoung, hyunwoo)
        mutual.forEachIndexed { i, a ->
            mutual.drop(i + 1).forEachIndexed { j, b ->
                friendships.put(
                    Friendship(
                        id = 500L + i * 10 + j, requesterId = a, receiverId = b, status = FriendshipStatus.ACCEPTED,
                        createdAt = LocalDateTime.of(2026, 7, 1, 0, 0), acceptedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
                    ),
                )
            }
        }
    }

    private fun code(block: () -> Unit): Pair<Int, String?> {
        val e = assertThrows<BusinessException> { block() }
        return e.code to e.message
    }

    private fun snackbar(msg: String) = ResponseCode.SNACKBAR_ERROR to msg

    private fun createPoint(invitees: List<Long>, betPoint: Long = BET) =
        service.create(me, invitees, "운동", "POINT", null, betPoint, TODAY, SIG)

    // ─── §1 조회 ─────────────────────────────────────────────────

    @Test
    fun `조회 - canBet 경계는 잔액 ≥ betPoint (같으면 true, 1 모자라면 false, 넘치면 true)`() {
        points.setBalance(minsu, BET)
        points.setBalance(jiyeon, BET - 1)
        points.setBalance(hyunwoo, BET + 1)

        val view = service.betEligibility(me, BET, listOf(minsu, jiyeon, hyunwoo))

        assertEquals(BET, view.betPoint, "판정 금액은 요청 그대로")
        assertEquals(
            listOf(BetEligibilityItemView(minsu, true), BetEligibilityItemView(jiyeon, false), BetEligibilityItemView(hyunwoo, true)),
            view.items,
        )
    }

    @Test
    fun `조회 - items 는 요청 순서 그대로, 같은 개수`() {
        points.setBalance(jiyeon, 0)

        val view = service.betEligibility(me, BET, listOf(hyunwoo, jiyeon, minsu, soyoung))

        assertEquals(listOf(hyunwoo, jiyeon, minsu, soyoung), view.items.map { it.userId })
        assertEquals(listOf(true, false, true, true), view.items.map { it.canBet })
    }

    @Test
    fun `조회 - 신청자 본인 잔액은 판정에 쓰지 않는다`() {
        points.setBalance(me, 0)
        assertEquals(listOf(true), service.betEligibility(me, BET, listOf(minsu)).items.map { it.canBet })
    }

    @Test
    fun `조회 - 친구 아님이 섞이면 700 으로 끝나고 잔액을 읽지도 않는다 (canBet 미노출)`() {
        assertEquals(snackbar(MSG_NOT_FRIEND), code { service.betEligibility(me, BET, listOf(minsu, notFriend)) })
        assertTrue(points.balanceReads.isEmpty(), "친구 아닌 사람의 잔액 정보가 새지 않게 판정 전에 끝난다")
    }

    @Test
    fun `조회 - 없는·비활성 사용자는 상대를 찾을 수 없어요`() {
        assertEquals(snackbar(MSG_OPPONENT_NOT_FOUND), code { service.betEligibility(me, BET, listOf(minsu, ghost)) })
        assertEquals(snackbar(MSG_OPPONENT_NOT_FOUND), code { service.betEligibility(me, BET, listOf(suspended)) })
        assertTrue(points.balanceReads.isEmpty())
    }

    @Test
    fun `조회 - 입력 문구 (금액 없음·1 미만, 목록 없음·빈 값, 5명 이상, 중복, 자기 자신)`() {
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.betEligibility(me, null, listOf(minsu)) })
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.betEligibility(me, 0, listOf(minsu)) })
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.betEligibility(me, -1, listOf(minsu)) })
        assertEquals(snackbar(MSG_OPPONENTS_EMPTY), code { service.betEligibility(me, BET, null) })
        assertEquals(snackbar(MSG_OPPONENTS_EMPTY), code { service.betEligibility(me, BET, emptyList()) })
        assertEquals(snackbar(MSG_TOO_MANY_OPPONENTS), code { service.betEligibility(me, BET, listOf(minsu, jiyeon, soyoung, hyunwoo, notFriend)) })
        assertEquals(snackbar(MSG_DUPLICATE_OPPONENT), code { service.betEligibility(me, BET, listOf(minsu, minsu)) })
        assertEquals(snackbar(MSG_SELF_CHALLENGE), code { service.betEligibility(me, BET, listOf(me)) })
    }

    @Test
    fun `조회 검증 순서 - 금액 → 목록 → 인원 → 중복 → 자기 자신 → 없는 사용자 → 친구 아님 (계약 §1 표)`() {
        // 금액이 목록보다 먼저
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.betEligibility(me, 0, null) })
        // 목록 없음이 그 뒤
        assertEquals(snackbar(MSG_OPPONENTS_EMPTY), code { service.betEligibility(me, BET, null) })
        // 5명 이상이 중복보다 먼저
        assertEquals(snackbar(MSG_TOO_MANY_OPPONENTS), code { service.betEligibility(me, BET, listOf(minsu, minsu, me, ghost, notFriend)) })
        // 중복이 자기 자신보다 먼저
        assertEquals(snackbar(MSG_DUPLICATE_OPPONENT), code { service.betEligibility(me, BET, listOf(me, minsu, minsu)) })
        // 자기 자신이 없는 사용자보다 먼저
        assertEquals(snackbar(MSG_SELF_CHALLENGE), code { service.betEligibility(me, BET, listOf(ghost, me)) })
        // 없는 사용자가 친구 아님보다 먼저
        assertEquals(snackbar(MSG_OPPONENT_NOT_FOUND), code { service.betEligibility(me, BET, listOf(notFriend, ghost)) })
        assertTrue(points.balanceReads.isEmpty())
    }

    @Test
    fun `조회와 생성은 같은 입력에 같은 문구를 낸다`() {
        val cases = listOf(
            emptyList(),
            listOf(minsu, jiyeon, soyoung, hyunwoo, notFriend),
            listOf(minsu, minsu),
            listOf(me),
            listOf(ghost),
            listOf(suspended),
            listOf(notFriend),
        )
        cases.forEach { invitees ->
            assertEquals(
                code { createPoint(invitees) },
                code { service.betEligibility(me, BET, invitees) },
                "invitees=$invitees",
            )
        }
    }

    @Test
    fun `조회 - 아무것도 쓰지 않는다`() {
        points.setBalance(jiyeon, 0)
        service.betEligibility(me, BET, listOf(minsu, jiyeon))

        assertTrue(points.calls.isEmpty())
        assertTrue(challenges.all().isEmpty())
        assertTrue(events.challengeEvents().isEmpty())
    }

    // ─── §2 생성 — 초대자 잔액 ───────────────────────────────────

    @Test
    fun `생성 - 초대자 1명 부족이면 700 이름 포함 문구`() {
        points.setBalance(jiyeon, BET - 1)

        assertEquals(snackbar("지연님의 포인트가 부족해서 걸 수 없어요"), code { createPoint(listOf(minsu, jiyeon)) })
    }

    @Test
    fun `생성 - 초대자 여러 명 부족이면 가운뎃점으로 초대 순 나열`() {
        points.setBalance(jiyeon, 0)
        points.setBalance(soyoung, BET - 1)

        assertEquals(snackbar("지연·소영님의 포인트가 부족해서 걸 수 없어요"), code { createPoint(listOf(jiyeon, minsu, soyoung)) })
        assertEquals(snackbar("소영·지연님의 포인트가 부족해서 걸 수 없어요"), code { createPoint(listOf(soyoung, minsu, jiyeon)) })
        assertEquals(
            ChallengeCommandService.inviteePointShortMessage(listOf("지연", "소영")),
            "지연·소영" + ChallengeCommandService.MSG_INVITEE_POINT_SHORT_SUFFIX,
        )
    }

    @Test
    fun `생성 - 초대자 부족이면 챌린지·계약서·알림·원장 미생성, 신청자 잔액 불변`() {
        points.setBalance(jiyeon, BET - 1)

        code { createPoint(listOf(minsu, jiyeon)) }

        assertTrue(challenges.all().isEmpty(), "INSERT 전에 막힌다")
        assertTrue(contracts.all().isEmpty())
        assertTrue(events.challengeEvents().isEmpty())
        assertTrue(points.ledger.isEmpty())
        assertTrue(points.calls.isEmpty(), "신청자 차감 시도조차 없다")
        assertEquals(M, points.balanceOf(me))
        assertEquals(BET - 1, points.balanceOf(jiyeon))
    }

    @Test
    fun `생성 - 초대자 잔액 = betPoint 면 통과 (조회와 같은 경계)`() {
        points.setBalance(minsu, BET)

        val c = createPoint(listOf(minsu))

        assertEquals(Bet.Point(BET), c.bet)
        assertEquals(M - BET, points.balanceOf(me))
        assertEquals(BET, points.balanceOf(minsu), "초대자는 생성 시 차감되지 않는다")
    }

    @Test
    fun `생성 - 초대자와 신청자가 동시에 부족하면 초대자 문구`() {
        points.setBalance(me, 0)
        points.setBalance(jiyeon, 0)

        assertEquals(snackbar("지연님의 포인트가 부족해서 걸 수 없어요"), code { createPoint(listOf(jiyeon)) })
    }

    @Test
    fun `생성 - 친구 아님이 초대자 부족보다 먼저`() {
        points.setBalance(jiyeon, 0)

        assertEquals(snackbar(MSG_NOT_FRIEND), code { createPoint(listOf(jiyeon, notFriend)) })
    }

    @Test
    fun `생성 - TEXT 는 초대자 잔액을 보지 않는다`() {
        points.setBalance(minsu, 0)

        service.create(me, listOf(minsu), "운동", "TEXT", "치킨", null, TODAY, SIG)

        assertTrue(points.balanceReads.isEmpty(), "TEXT 는 잔액 조회 자체가 없다")
        assertTrue(points.calls.isEmpty())
        assertEquals(1, challenges.all().size)
    }

    // ─── point-ledger L14 — 초대자끼리 친구 (계약 §7) ─────────────────────

    /** 신청자와만 친구인 두 사람 — 서로 친구가 아니고, 기존 초대자들과도 친구가 아니다. */
    private val loner1 = 11L
    private val loner2 = 12L

    private fun seedLoners() {
        users.put(user(loner1, "외톨"))
        users.put(user(loner2, "홀로"))
        listOf(loner1, loner2).forEachIndexed { i, id ->
            friendships.put(
                Friendship(
                    id = 900L + i, requesterId = id, receiverId = me, status = FriendshipStatus.ACCEPTED,
                    createdAt = LocalDateTime.of(2026, 7, 1, 0, 0), acceptedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
                ),
            )
            points.setBalance(id, M)
        }
    }

    @Test
    fun `L14 조회 - nonFriendPairs 는 요청 userIds 안의 친구 아닌 쌍을 초대 순으로, 신청자 제외`() {
        seedLoners()

        val view = service.betEligibility(me, BET, listOf(minsu, loner1, jiyeon, loner2))

        // (minsu,loner1) (minsu,loner2) (loner1,jiyeon) (loner1,loner2) (jiyeon,loner2) — minsu·jiyeon 은 서로 친구.
        assertEquals(
            listOf(minsu to loner1, minsu to loner2, loner1 to jiyeon, loner1 to loner2, jiyeon to loner2),
            view.nonFriendPairs,
        )
        assertEquals(4, view.items.size, "판정은 그대로 내린다")
    }

    @Test
    fun `L14 조회 - 1명이면 계산하지 않고 빈 목록, 모두 친구면 빈 목록`() {
        seedLoners()
        assertEquals(emptyList<Pair<Long, Long>>(), service.betEligibility(me, BET, listOf(loner1)).nonFriendPairs)
        assertEquals(emptyList<Pair<Long, Long>>(), service.betEligibility(me, BET, listOf(minsu, jiyeon, soyoung)).nonFriendPairs)
    }

    @Test
    fun `L14 생성 - POINT 3명 이상에 친구 아닌 초대자 쌍이 있으면 첫 쌍 이름으로 700, 아무것도 쓰지 않는다`() {
        seedLoners()

        assertEquals(
            snackbar("민수·외톨님은 서로 친구가 아니어서 포인트 내기를 함께할 수 없어요"),
            code { createPoint(listOf(minsu, jiyeon, loner1, loner2)) },
        )
        assertTrue(challenges.all().isEmpty())
        assertTrue(points.calls.isEmpty(), "신청자 차감 전에 막힌다")
    }

    @Test
    fun `L14 생성 - 순서는 친구 아님(신청자와) 다음, 초대자 잔액 앞`() {
        seedLoners()
        // 신청자와 친구가 아닌 사람이 섞이면 그 문구가 먼저.
        assertEquals(snackbar(MSG_NOT_FRIEND), code { createPoint(listOf(loner1, loner2, notFriend)) })
        // 초대자 잔액 부족과 L14 가 동시에면 L14 가 먼저.
        points.setBalance(loner1, 0)
        assertEquals(
            snackbar("외톨·홀로님은 서로 친구가 아니어서 포인트 내기를 함께할 수 없어요"),
            code { createPoint(listOf(loner1, loner2)) },
        )
    }

    @Test
    fun `L14 생성 - TEXT 는 초대자끼리 친구가 아니어도 걸린다(G8 그대로)`() {
        seedLoners()

        service.create(me, listOf(loner1, loner2), "운동", "TEXT", "치킨", null, TODAY, SIG)

        assertEquals(1, challenges.all().size)
    }

    private fun user(id: Long, nickname: String, status: UserStatus = UserStatus.ACTIVE) = User(
        id = id, kakaoId = id, nickname = nickname, profileImageUrl = null, phoneNumber = null, phoneVerified = false,
        fcmToken = null, status = status,
        createdAt = LocalDateTime.of(2026, 7, 1, 0, 0), updatedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
    )
}
