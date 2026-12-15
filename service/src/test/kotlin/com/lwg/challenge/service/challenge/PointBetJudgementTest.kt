package com.lwg.challenge.service.challenge

import com.lwg.challenge.core.time.KstTime
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.Participant
import com.lwg.challenge.domain.challenge.ParticipantRole
import com.lwg.challenge.domain.challenge.oneOnOne
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.verification.Verification
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.service.point.FakePointRepository
import com.lwg.challenge.service.point.PointService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 포인트 배팅 — 정산·만료 환불 (point-bet 계약 §5·§6, 계획 §8-2 · point-ledger L4·L5).
 *
 * 정산 경로 셋(자정 판정 · 1:1 기권 · 그룹에서 1명 남는 기권)이 전부 `judge` 한 곳을 타는지, 재실행이 중복 지급을
 * 만들지 않는지(멱등), 남은 2명+ 그룹 기권은 정산하지 않는지, 만료가 서명자 전원을 환불하는지를 본다.
 */
class PointBetJudgementTest {

    private val challenges = FakeChallenges()
    private val verifications = FakeVerifications()
    private val userRecords = FakeUserRecords()
    private val points = FakePointRepository()
    private val events = RecordingEventPublisher()

    /** 마감(2026-08-25 00:00 KST) 5분 뒤. */
    private val clock = Clock.fixed(Instant.parse("2026-08-24T15:05:00Z"), KstTime.ZONE)
    private val judgement = ChallengeJudgementService(challenges, verifications, userRecords, clock, PointService(points))
    /** 기권은 마감 전에만 된다(challenge-detail-ux D2) — 기권 경로 정산 테스트는 마감 전 시각에서 부른다. */
    private val beforeDeadline = Clock.fixed(Instant.parse("2026-08-24T05:00:00Z"), KstTime.ZONE)
    private val forfeit = ChallengeForfeitService(challenges, verifications, judgement, events, beforeDeadline)

    private companion object {
        const val ID = 7L
        const val A = 1L // 신청자
        const val B = 2L
        const val C = 3L
        const val D = 4L
        const val BET = 1_000L
    }

    init {
        // 서명 때 이미 차감됐다고 보고 0 에서 시작 — 정산·환불로 들어온 몫만 남는다.
        listOf(A, B, C, D).forEach { points.setBalance(it, 0) }
    }

    private fun seedOneOnOne(bet: Bet = Bet.Point(BET)) {
        challenges.put(
            oneOnOne(
                id = ID, challengerId = A, opponentId = B, challengerMission = "운동", opponentMission = "독서",
                betContent = "unused", challengeDate = LocalDate.of(2026, 8, 24), deadline = LocalDateTime.of(2026, 8, 25, 0, 0),
                status = ChallengeStatus.IN_PROGRESS, result = null, createdAt = LocalDateTime.of(2026, 8, 24, 9, 0),
                completedAt = null, forfeitedBy = null, bet = bet,
            ),
        )
        listOf(A, B).forEach { seedVerification(it, VerificationStatus.PENDING) }
    }

    /** A·B·C 서명, D 거절 — 진행 중 3명 판. */
    private fun seedGroup() {
        challenges.put(
            challenge(
                status = ChallengeStatus.IN_PROGRESS,
                participants = listOf(signed(A, ParticipantRole.CHALLENGER), signed(B), signed(C), Participant.invited(D).copy(rejected = true)),
            ),
        )
        listOf(A, B, C).forEach { seedVerification(it, VerificationStatus.PENDING) }
    }

    private fun seedVerification(userId: Long, status: VerificationStatus) {
        val existing = verifications.all().firstOrNull { it.userId == userId && it.challengeId == ID }
        verifications.save(
            Verification(
                id = existing?.id, challengeId = ID, userId = userId, status = status,
                photoUrl = if (status == VerificationStatus.VERIFIED) "$ID/$userId/p.jpg" else null,
                verifiedAt = if (status == VerificationStatus.VERIFIED) LocalDateTime.of(2026, 8, 24, 12, 0) else null,
                createdAt = LocalDateTime.of(2026, 8, 24, 9, 5),
            ),
        )
    }

    private fun stored() = challenges.findById(ID)!!
    /** 이 판의 BET_TRANSFER 중 받는 쪽(+) 행 — `받는 사람 ← 낸 사람 : 금액`. */
    private fun transfersIn() = points.findLedgerByChallenge(ID)
        .filter { it.reason == PointReason.BET_TRANSFER && it.amount > 0 }
        .map { Triple(it.userId, it.counterpartyUserId!!, it.amount) }

    /** 소멸 없음(Σpayout = pot) + 불변식 1(LOCK 가정 + RELEASE = 0, Σ TRANSFER = 0) + payout = 내 RELEASE + TRANSFER. */
    private fun assertInvariant(c: Challenge) {
        assertEquals(c.pot, c.signed.sumOf { it.payout!! }, "Σpayout = pot (소멸 없음)")
        val rows = points.findLedgerByChallenge(ID)
        assertEquals(c.pot, rows.filter { it.reason == PointReason.BET_RELEASE }.sumOf { it.amount }, "Σ RELEASE = −Σ LOCK")
        assertEquals(0L, rows.filter { it.reason == PointReason.BET_TRANSFER }.sumOf { it.amount }, "Σ TRANSFER = 0")
        c.signed.forEach { p -> assertEquals(rows.filter { it.userId == p.userId }.sumOf { it.amount }, p.payout, "payout(${p.userId})") }
    }

    // ─── 정산 (판정 배치) ─────────────────────────────────────────

    @Test
    fun `1대1 판정 - 승자가 판돈 전부, 패자 payout 0, 진 사람 몫이 BET_TRANSFER 한 쌍으로`() {
        seedOneOnOne()
        seedVerification(A, VerificationStatus.VERIFIED)

        assertTrue(judgement.judge(ID))

        val c = stored()
        assertEquals(listOf(2 * BET, 0L), c.participants.map { it.payout })
        assertEquals(listOf(Triple(A, B, BET)), transfersIn())
        assertEquals(2 * BET, points.balanceOf(A))
        assertEquals(0L, points.balanceOf(B), "RELEASE +BET 후 TRANSFER −BET")
        assertInvariant(c)
    }

    @Test
    fun `판정 재실행 - 두 번째는 false, 원장·잔액·payout 불변 (멱등)`() {
        seedOneOnOne()
        seedVerification(A, VerificationStatus.VERIFIED)
        judgement.judge(ID)
        val ledgerBefore = points.ledger.toList()
        val before = stored()

        assertFalse(judgement.judge(ID))

        assertEquals(ledgerBefore, points.ledger)
        assertEquals(2 * BET, points.balanceOf(A))
        assertEquals(before, stored())
    }

    @Test
    fun `전원 BOTH_LOSE - 소멸 없이 각자 자기 몫 RELEASE, 흐름 0, payout 전원 BET (L4)`() {
        seedOneOnOne()

        judgement.judge(ID)

        val c = stored()
        assertEquals(listOf(PointReason.BET_RELEASE, PointReason.BET_RELEASE), points.ledger.map { it.reason })
        assertEquals(listOf(BET, BET), c.participants.map { it.payout })
        assertInvariant(c)
    }

    @Test
    fun `양측 인증 DRAW - 판돈을 나눠 원금 회수`() {
        seedOneOnOne()
        seedVerification(A, VerificationStatus.VERIFIED)
        seedVerification(B, VerificationStatus.VERIFIED)

        judgement.judge(ID)

        assertEquals(listOf(BET, BET), stored().participants.map { it.payout })
        assertTrue(transfersIn().isEmpty(), "받는 사람의 몫은 본인에게 그대로 — 흐름 없음")
        assertInvariant(stored())
    }

    @Test
    fun `TEXT 판정 - 원장 0, payout null`() {
        seedOneOnOne(bet = Bet.Text("치킨"))
        seedVerification(A, VerificationStatus.VERIFIED)

        assertTrue(judgement.judge(ID))

        assertTrue(points.calls.isEmpty())
        assertTrue(stored().participants.all { it.payout == null })
    }

    // ─── 정산 (기권 경로) ─────────────────────────────────────────

    @Test
    fun `1대1 기권 - 즉시 정산, 남은 사람이 판돈 전부, 이후 배치 재실행은 중복 지급 0`() {
        seedOneOnOne()

        forfeit.forfeit(B, ID)

        assertEquals(ChallengeStatus.COMPLETED, stored().status)
        assertEquals(listOf(2 * BET, 0L), stored().participants.map { it.payout })
        assertEquals(listOf(Triple(A, B, BET)), transfersIn())
        val ledgerBefore = points.ledger.toList()

        assertFalse(judgement.judge(ID), "이미 COMPLETED")
        assertEquals(ledgerBefore, points.ledger)
        assertEquals(2 * BET, points.balanceOf(A))
    }

    @Test
    fun `그룹 기권으로 2명 남음 - 정산하지 않는다 (payout 전원 null, 원장 0)`() {
        seedGroup()

        forfeit.forfeit(B, ID)

        assertEquals(ChallengeStatus.IN_PROGRESS, stored().status)
        assertEquals(Outcome.LOSE, stored().participantOf(B)!!.outcome)
        assertTrue(stored().participants.all { it.payout == null }, "기권자 payout 도 종료 전까지 null (계약 §0.4)")
        assertTrue(points.calls.isEmpty())
    }

    @Test
    fun `그룹 기권으로 1명 남음 - 즉시 정산, 남은 1명이 판돈 전부, 기권자 0, 거절자 null`() {
        seedGroup()
        forfeit.forfeit(B, ID)

        forfeit.forfeit(C, ID)

        val c = stored()
        assertEquals(ChallengeStatus.COMPLETED, c.status)
        assertEquals(listOf(3 * BET, 0L, 0L, null), c.participants.map { it.payout })
        assertEquals(listOf(Triple(A, B, BET), Triple(A, C, BET)), transfersIn())
        assertTrue(points.findLedgerByUser(D).isEmpty(), "거절자는 원장 0")
        assertInvariant(c)
    }

    @Test
    fun `그룹 기권 후 자정 판정 - 남은 2명 중 인증자만 받는다`() {
        seedGroup()
        forfeit.forfeit(B, ID)
        seedVerification(C, VerificationStatus.VERIFIED)

        judgement.judge(ID)

        val c = stored()
        // A 미인증·C 인증 → C WIN, A LOSE, B(기권) LOSE.
        assertEquals(listOf(0L, 0L, 3 * BET, null), c.participants.map { it.payout })
        assertEquals(listOf(Triple(C, A, BET), Triple(C, B, BET)), transfersIn())
        assertInvariant(c)
    }

    // ─── 만료 환불 ───────────────────────────────────────────────

    @Test
    fun `만료 POINT - 서명자 전원 BET_REFUND, 미서명자 원장 0, 재실행은 중복 환불 0`() {
        challenges.put(
            challenge(
                status = ChallengeStatus.PENDING,
                participants = listOf(signed(A, ParticipantRole.CHALLENGER), signed(C), Participant.invited(B)),
            ),
        )

        assertTrue(judgement.expire(ID))

        assertEquals(ChallengeStatus.EXPIRED, stored().status)
        val refunds = points.findLedgerByChallenge(ID)
        assertEquals(listOf(A, C), refunds.map { it.userId }, "userId 오름차순")
        assertTrue(refunds.all { it.reason == PointReason.BET_REFUND && it.amount == BET })
        assertTrue(points.findLedgerByUser(B).isEmpty())

        assertFalse(judgement.expire(ID))
        assertEquals(2, points.findLedgerByChallenge(ID).size)
    }

    @Test
    fun `만료 TEXT - 원장 0`() {
        challenges.put(
            challenge(
                status = ChallengeStatus.PENDING,
                participants = listOf(signed(A, ParticipantRole.CHALLENGER), Participant.invited(B)),
                bet = Bet.Text("치킨"),
            ),
        )

        assertTrue(judgement.expire(ID))
        assertTrue(points.calls.isEmpty())
    }

    // ─── fixtures ────────────────────────────────────────────────

    private fun signed(userId: Long, role: ParticipantRole = ParticipantRole.OPPONENT) = Participant(
        userId = userId, role = role, mission = "m$userId", signatureData = "s", signedAt = LocalDateTime.of(2026, 8, 24, 9, 0),
        rejected = false, outcome = null, forfeited = false,
    )

    private fun challenge(status: ChallengeStatus, participants: List<Participant>, bet: Bet = Bet.Point(BET)) = Challenge(
        id = ID,
        participants = participants,
        bet = bet,
        challengeDate = LocalDate.of(2026, 8, 24),
        deadline = LocalDateTime.of(2026, 8, 25, 0, 0),
        status = status,
        createdAt = LocalDateTime.of(2026, 8, 24, 9, 0),
        completedAt = null,
    )
}
