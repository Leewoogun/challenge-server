package com.lwg.challenge.service.challenge

import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.common.exception.BusinessException
import com.lwg.challenge.domain.friend.Friendship
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.photo.PhotoStorage
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_BET_LENGTH
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_BET_MISMATCH
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_BET_POINT_INVALID
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_BET_TYPE_INVALID
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_MISSION_LENGTH
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_NOT_FRIEND
import com.lwg.challenge.service.challenge.ChallengeCommandService.Companion.MSG_POINT_INSUFFICIENT
import com.lwg.challenge.service.point.FakePointRepository
import com.lwg.challenge.service.point.PointService
import com.lwg.challenge.service.verification.VerificationService
import com.lwg.challenge.service.verification.VerificationSubmitTransactionalWorker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime

/**
 * 포인트 배팅 — 명령 경로 (point-bet 계약 §2·§4·§5, 계획 §8-2).
 *
 * 생성 검증 순서·문구, 생성/수락 차감, 잔액 부족, 파기·취소 환불, 원장 0 인 경로(TEXT·지금 시작 제외자·시작으로 끝난 거절).
 *
 * ⚠️ fake 는 트랜잭션 롤백을 흉내 내지 못한다. 생성 잔액 부족에서 **챌린지·참가자 행이 사라지는 것**은 롤백의 몫이라
 * 통합 테스트가 본다 — 여기서는 "차감·원장·계약서·알림이 하나도 안 생겼다" 까지 본다.
 */
class PointBetCommandServiceTest {

    private companion object {
        const val SIG = """{"v":1,"g":1000,"s":[[100,200,110,210]]}"""
        const val TODAY = "2026-07-28"
        const val BET = 10_000L
    }

    private val clock: Clock = Clock.fixed(Instant.parse("2026-07-28T05:00:00Z"), KstTime.ZONE)

    private val me = 1L
    private val minsu = 2L
    private val jiyeon = 3L
    private val hyunwoo = 4L
    private val notFriend = 9L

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
        listOf(me to "나", minsu to "민수", jiyeon to "지연", hyunwoo to "현우", notFriend to "남남")
            .forEach { (id, name) -> users.put(user(id, name)) }
        listOf(minsu, jiyeon, hyunwoo).forEachIndexed { i, id ->
            friendships.put(
                Friendship(
                    id = 100L + i, requesterId = me, receiverId = id, status = FriendshipStatus.ACCEPTED,
                    createdAt = LocalDateTime.of(2026, 7, 1, 0, 0), acceptedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
                ),
            )
        }
        listOf(me, minsu, jiyeon, hyunwoo, notFriend).forEach { points.setBalance(it, 1_000_000) }
        // point-ledger L14 — POINT 3명 이상은 초대자끼리도 친구여야 한다. 이 클래스의 그룹 POINT 시나리오(L14 이전 작성)가
        //    뜻을 유지하도록 초대자끼리도 서로 친구로 둔다. L14 거부 자체는 BetEligibilityServiceTest·E2E S14 가 본다.
        val mutual = listOf(minsu, jiyeon, hyunwoo)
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

    private fun createPoint(invitees: List<Long>, betPoint: Long = BET): Challenge =
        service.create(me, invitees, "운동", "POINT", null, betPoint, TODAY, SIG)

    private fun code(block: () -> Unit): Pair<Int, String?> {
        val e = assertThrows<BusinessException> { block() }
        return e.code to e.message
    }

    private fun snackbar(msg: String) = ResponseCode.SNACKBAR_ERROR to msg

    private fun ledgerOf(challengeId: Long, reason: PointReason) =
        points.findLedgerByChallenge(challengeId).filter { it.reason == reason }

    // ─── 1. 생성 검증 순서·문구 (계약 §2 에러 표) ─────────────────────

    @Test
    fun `생성 검증 - betType 없음·두 값 밖은 내기 종류 문구`() {
        assertEquals(snackbar(MSG_BET_TYPE_INVALID), code { service.create(me, listOf(minsu), "운동", null, "치킨", null, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_TYPE_INVALID), code { service.create(me, listOf(minsu), "운동", "MONEY", "치킨", null, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_TYPE_INVALID), code { service.create(me, listOf(minsu), "운동", "text", "치킨", null, TODAY, SIG) })
    }

    @Test
    fun `생성 검증 - 조합 불일치 (TEXT 에 betPoint, POINT 에 betContent 빈 문자열 포함)`() {
        assertEquals(snackbar(MSG_BET_MISMATCH), code { service.create(me, listOf(minsu), "운동", "TEXT", "치킨", 100L, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_MISMATCH), code { service.create(me, listOf(minsu), "운동", "POINT", "치킨", 100L, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_MISMATCH), code { service.create(me, listOf(minsu), "운동", "POINT", "", 100L, TODAY, SIG) })
    }

    @Test
    fun `생성 검증 - TEXT 내기 길이는 기존 문구 (null 포함)`() {
        assertEquals(snackbar(MSG_BET_LENGTH), code { service.create(me, listOf(minsu), "운동", "TEXT", null, null, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_LENGTH), code { service.create(me, listOf(minsu), "운동", "TEXT", "   ", null, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_LENGTH), code { service.create(me, listOf(minsu), "운동", "TEXT", "가".repeat(101), null, TODAY, SIG) })
    }

    @Test
    fun `생성 검증 - POINT betPoint 없음·1 미만`() {
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.create(me, listOf(minsu), "운동", "POINT", null, null, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.create(me, listOf(minsu), "운동", "POINT", null, 0L, TODAY, SIG) })
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.create(me, listOf(minsu), "운동", "POINT", null, -5L, TODAY, SIG) })
    }

    @Test
    fun `생성 검증 순서 - 종류 → 조합 → 미션 → 금액 → 서명 → 친구 → 잔액`() {
        // 종류가 조합·미션보다 먼저
        assertEquals(snackbar(MSG_BET_TYPE_INVALID), code { service.create(me, listOf(minsu), "", null, "x", 1L, TODAY, "bad") })
        // 조합이 미션보다 먼저
        assertEquals(snackbar(MSG_BET_MISMATCH), code { service.create(me, listOf(minsu), "", "POINT", "x", 0L, TODAY, "bad") })
        // 미션이 금액보다 먼저
        assertEquals(snackbar(MSG_MISSION_LENGTH), code { service.create(me, listOf(minsu), "", "POINT", null, 0L, TODAY, "bad") })
        // 금액이 서명보다 먼저
        assertEquals(snackbar(MSG_BET_POINT_INVALID), code { service.create(me, listOf(minsu), "운동", "POINT", null, 0L, TODAY, "bad") })
        // 친구가 잔액보다 먼저 — 친구 아님 + 잔액 부족이면 친구 문구
        points.setBalance(me, 0)
        assertEquals(snackbar(MSG_NOT_FRIEND), code { service.create(me, listOf(notFriend), "운동", "POINT", null, BET, TODAY, SIG) })
        assertTrue(points.calls.isEmpty(), "입력·권한으로 거부될 요청은 사용자 행을 건드리지 않는다")
    }

    // ─── 2. 생성 차감 ─────────────────────────────────────────────

    @Test
    fun `생성 POINT - 신청자만 차감 + BET_LOCK 1행, 초대자는 0, 계약서 내기 행은 금액`() {
        val c = createPoint(listOf(minsu, jiyeon))

        assertEquals(Bet.Point(BET), challenges.findById(c.id!!)!!.bet)
        assertEquals(1_000_000 - BET, points.balanceOf(me))
        assertEquals(1_000_000L, points.balanceOf(minsu))
        val lock = ledgerOf(c.id!!, PointReason.BET_LOCK).single()
        assertEquals(me, lock.userId)
        assertEquals(-BET, lock.amount)
        assertTrue(contracts.findByChallengeId(c.id!!)!!.content.contains("· 내기: 10,000 포인트\n"))
        assertEquals(BET, c.pot, "판돈 = 서명 1명 × betPoint")
    }

    @Test
    fun `생성 POINT 잔액 부족 - 700 포인트가 부족해요, 잔액·원장·계약서·알림 모두 그대로`() {
        points.setBalance(me, BET - 1)

        assertEquals(snackbar(MSG_POINT_INSUFFICIENT), code { createPoint(listOf(minsu)) })

        assertEquals(BET - 1, points.balanceOf(me))
        assertTrue(points.ledger.isEmpty())
        assertTrue(contracts.all().isEmpty(), "계약서가 생기지 않는다")
        assertTrue(events.challengeEvents().isEmpty(), "알림이 발행되지 않는다")
    }

    @Test
    fun `생성 TEXT - 원장 0행, 계약서 내기 행은 기존 그대로`() {
        val c = service.create(me, listOf(minsu), "운동", "TEXT", "  치킨 사기 ", null, TODAY, SIG)

        assertEquals(Bet.Text("치킨 사기"), c.bet)
        assertTrue(points.calls.isEmpty())
        assertNull(c.pot)
        assertTrue(contracts.findByChallengeId(c.id!!)!!.content.contains("· 내기: 치킨 사기\n"))
    }

    // ─── 3. 수락 차감 ─────────────────────────────────────────────

    @Test
    fun `수락 POINT - 수락자 차감 + BET_LOCK, 마지막 수락으로 시작해도 같다`() {
        val c = createPoint(listOf(minsu))

        val started = service.accept(minsu, c.id!!, "독서", SIG)

        assertEquals(ChallengeStatus.IN_PROGRESS, started.status)
        assertEquals(1_000_000 - BET, points.balanceOf(minsu))
        assertEquals(setOf(me, minsu), ledgerOf(c.id!!, PointReason.BET_LOCK).map { it.userId }.toSet())
        assertEquals(2 * BET, started.pot)
    }

    @Test
    fun `수락 POINT 잔액 부족 - 705 포인트가 부족해요, 서명 미기록·잔액 불변·원장 0`() {
        val c = createPoint(listOf(minsu, jiyeon))
        points.setBalance(minsu, BET - 1)
        events.clear()

        assertEquals(
            ResponseCode.ONE_BUTTON_DIALOG_ERROR to MSG_POINT_INSUFFICIENT,
            code { service.accept(minsu, c.id!!, "독서", SIG) },
        )

        val stored = challenges.findById(c.id!!)!!
        assertEquals(ParticipantResponse.WAITING, stored.participantOf(minsu)!!.response)
        assertNull(stored.participantOf(minsu)!!.signedAt)
        assertEquals(BET - 1, points.balanceOf(minsu))
        assertTrue(points.findLedgerByUser(minsu).isEmpty())
        assertTrue(events.challengeEvents().isEmpty())
    }

    @Test
    fun `수락 TEXT - 원장 0행`() {
        val c = service.create(me, listOf(minsu), "운동", "TEXT", "치킨", null, TODAY, SIG)
        service.accept(minsu, c.id!!, "독서", SIG)

        assertTrue(points.ledger.isEmpty())
    }

    // ─── 4. 환불 경로 (계약 §5) ───────────────────────────────────

    @Test
    fun `거절 G29 - 4명에서 한 명 거절은 파기가 아니라 환불 0, 서명자 차감 유지`() {
        val c = createPoint(listOf(minsu, jiyeon, hyunwoo))
        service.accept(minsu, c.id!!, "독서", SIG)

        val after = service.reject(jiyeon, c.id!!)

        assertEquals(ChallengeStatus.PENDING, after.status, "G29 — 한 명의 거절로 파기하지 않는다(현우 대기 중)")
        assertTrue(ledgerOf(c.id!!, PointReason.BET_REFUND).isEmpty())
        assertEquals(1_000_000 - BET, points.balanceOf(me))
        assertEquals(1_000_000 - BET, points.balanceOf(minsu))
        assertTrue(points.findLedgerByUser(jiyeon).isEmpty(), "거절자는 원장 0")
    }

    @Test
    fun `거절 1대1 - 파기 환불 (신청자)`() {
        val c = createPoint(listOf(minsu))

        service.reject(minsu, c.id!!)

        assertEquals(listOf(me), ledgerOf(c.id!!, PointReason.BET_REFUND).map { it.userId })
        assertEquals(1_000_000L, points.balanceOf(me))
    }

    @Test
    fun `거절로 서명 2명 미만 파기 - 신청자 환불`() {
        val c = createPoint(listOf(minsu, jiyeon))
        assertEquals(ChallengeStatus.PENDING, service.reject(minsu, c.id!!).status, "아직 지연이 남았다")
        assertTrue(ledgerOf(c.id!!, PointReason.BET_REFUND).isEmpty(), "파기 전에는 환불하지 않는다")

        val after = service.reject(jiyeon, c.id!!)

        assertEquals(ChallengeStatus.REJECTED, after.status)
        assertEquals(listOf(me), ledgerOf(c.id!!, PointReason.BET_REFUND).map { it.userId })
        assertEquals(1_000_000L, points.balanceOf(me))
    }

    @Test
    fun `거절이 시작으로 끝나면 환불 0`() {
        val c = createPoint(listOf(minsu, jiyeon))
        service.accept(minsu, c.id!!, "독서", SIG)

        val after = service.reject(jiyeon, c.id!!)

        assertEquals(ChallengeStatus.IN_PROGRESS, after.status)
        assertTrue(ledgerOf(c.id!!, PointReason.BET_REFUND).isEmpty())
        assertEquals(1_000_000 - BET, points.balanceOf(me))
        assertEquals(1_000_000 - BET, points.balanceOf(minsu))
    }

    @Test
    fun `신청 취소 - 서명자 전원 환불, 원장은 챌린지 삭제 후에도 남는다`() {
        val c = createPoint(listOf(minsu, jiyeon))
        service.accept(minsu, c.id!!, "독서", SIG)

        service.cancel(me, c.id!!)

        assertNull(challenges.findById(c.id!!))
        assertEquals(setOf(me, minsu), ledgerOf(c.id!!, PointReason.BET_REFUND).map { it.userId }.toSet())
        assertEquals(1_000_000L, points.balanceOf(me))
        assertEquals(1_000_000L, points.balanceOf(minsu))
        assertTrue(points.findLedgerByUser(jiyeon).isEmpty())
    }

    @Test
    fun `지금 시작 - 제외자는 원장 0, 서명자 환불 없음`() {
        val c = createPoint(listOf(minsu, jiyeon, hyunwoo))
        service.accept(minsu, c.id!!, "독서", SIG)

        val started = service.startNow(me, c.id!!)

        assertEquals(ChallengeStatus.IN_PROGRESS, started.status)
        assertTrue(points.findLedgerByUser(jiyeon).isEmpty())
        assertTrue(points.findLedgerByUser(hyunwoo).isEmpty())
        assertTrue(ledgerOf(c.id!!, PointReason.BET_REFUND).isEmpty())
        assertEquals(2 * BET, started.pot)
    }

    @Test
    fun `TEXT 판 - 생성·수락·거절 파기·취소 어디서도 원장 0`() {
        val a = service.create(me, listOf(minsu, jiyeon), "운동", "TEXT", "치킨", null, TODAY, SIG)
        service.reject(minsu, a.id!!)
        assertEquals(ChallengeStatus.REJECTED, service.reject(jiyeon, a.id!!).status)
        val b = service.create(me, listOf(minsu), "운동", "TEXT", "치킨", null, TODAY, SIG)
        service.cancel(me, b.id!!)

        assertTrue(points.calls.isEmpty())
    }

    // ─── 5. 상세 settlementSentence (P15) ──────────────────────────

    private val noPhotos = object : PhotoStorage {
        override fun store(challengeId: Long, userId: Long, bytes: ByteArray): String = error("not used")
        override fun read(key: String): ByteArray? = null
        override fun delete(key: String) = Unit
    }

    private val detailService = ChallengeDetailService(
        challengeRepository = challenges,
        contractRepository = contracts,
        userRepository = users,
        verificationService = VerificationService(
            challenges, verifications, noPhotos,
            VerificationSubmitTransactionalWorker(challenges, verifications, noPhotos, clock, events),
        ),
        clock = clock,
        pointRepository = points,
    )

    @Test
    fun `상세 settlementSentence - POINT 는 non-null 이고 계약서 본문에 같은 문자열이 들어 있다`() {
        val c = createPoint(listOf(minsu, jiyeon))

        val detail = detailService.getDetail(me, c.id!!)

        assertNotNull(detail.settlementSentence)
        val sentence = detail.settlementSentence!!
        assertEquals(ContractContent.SETTLEMENT_POINT, sentence)
        assertTrue(contracts.findByChallengeId(c.id!!)!!.content.contains(sentence))
        assertEquals(detail.contract!!.content, contracts.findByChallengeId(c.id!!)!!.content)
        assertTrue(detail.contract!!.content.contains(sentence))
    }

    @Test
    fun `상세 settlementSentence - TEXT 는 null 이고 본문에 정산 문장이 없다`() {
        val c = service.create(me, listOf(minsu), "운동", "TEXT", "치킨", null, TODAY, SIG)

        val detail = detailService.getDetail(me, c.id!!)

        assertNull(detail.settlementSentence)
        assertTrue(!detail.contract!!.content.contains(ContractContent.SETTLEMENT_POINT))
    }

    @Test
    fun `상세 settlementSentence - 계약서 없는 옛 행이면 POINT 라도 null (ruleSentence 와 같은 규칙)`() {
        val c = createPoint(listOf(minsu, jiyeon))
        contracts.deleteByChallengeId(c.id!!)

        val detail = detailService.getDetail(me, c.id!!)

        assertNull(detail.settlementSentence)
        assertNull(detail.ruleSentence)
    }

    @Test
    fun `상세 ruleSentence - G29 3명 이상이면 항상 CONTINUE 문장이고 본문에 정산 문장 바로 앞에 있다`() {
        val c = createPoint(listOf(minsu, jiyeon))

        val detail = detailService.getDetail(me, c.id!!)

        assertEquals(ContractContent.RULE_CONTINUE, detail.ruleSentence)
        assertTrue(
            detail.contract!!.content.endsWith(
                "${ContractContent.RULE_CONTINUE}\n${ContractContent.SETTLEMENT_POINT}\n서명한 맹세는 무를 수 없다.",
            ),
            detail.contract!!.content,
        )
    }

    // ─── 6. 목록 뷰에 내기가 그대로 실린다 ────────────────────────────

    @Test
    fun `받은 도전장·시작 대기 뷰 - bet 은 Bet 그대로`() {
        val c = createPoint(listOf(minsu, jiyeon))
        service.accept(minsu, c.id!!, "독서", SIG)

        assertEquals(Bet.Point(BET), service.listReceived(jiyeon).single().bet)
        assertEquals(Bet.Point(BET), service.listWaiting(minsu).single().bet)
    }

    private fun user(id: Long, nickname: String) = User(
        id = id, kakaoId = id, nickname = nickname, profileImageUrl = null, phoneNumber = null, phoneVerified = false,
        fcmToken = null, status = UserStatus.ACTIVE,
        createdAt = LocalDateTime.of(2026, 7, 1, 0, 0), updatedAt = LocalDateTime.of(2026, 7, 1, 0, 0),
    )
}
