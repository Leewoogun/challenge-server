package com.lwg.challenge.service.ledger

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.domain.notification.NotificationType
import com.lwg.challenge.domain.point.FriendLedger
import com.lwg.challenge.domain.point.LedgerSettlement
import com.lwg.challenge.domain.point.LedgerSettlementRepository
import com.lwg.challenge.domain.point.PointLedgerEntry
import com.lwg.challenge.domain.point.PointReason
import com.lwg.challenge.domain.point.PointRepository
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserRepository
import com.lwg.challenge.service.notification.SettlementNotificationEvent
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 포인트 장부·정산 (point-ledger 계약 §1~§4, spec L6~L10).
 *
 * ## 금액의 원본은 원장이다
 *
 * 장부 금액은 매 요청 원장(`point_ledger`, 뷰 `friend_point_balances`)에서 계산한다(L15). `point_settlements` 는 "보냈어요"
 * 기록과 확정 이력일 뿐 금액의 원본이 아니다. L9(확정 금액) 판정은 [FriendLedger.of] 한 곳에 있다 — 목록·친구별 장부·확정이
 * 같은 함수를 써서 앱이 받은 `confirmAmount` 를 그대로 `expectedAmount` 로 보내면 서버 금액과 같다.
 *
 * ## 🔴 동시성 — 두 사용자 행을 `user_id` 오름차순으로 잠그고 읽는다 (계약 §4)
 *
 * 보냈어요·받았어요는 *"장부를 읽고 → 그 값으로 쓴다"* 라 판 결과 정산(`PointService.settle`, 같은 사용자 행을 같은 순서로
 * 조건부 UPDATE)과 겹치면 낡은 값으로 쓸 수 있다. [PointRepository.lockUsers] 로 먼저 잠그면 한쪽이 뒤로 밀리고, 잠근 뒤의
 * 조회는 앞 트랜잭션이 커밋한 원장을 본다. 판 결과가 먼저 끝나 금액이 바뀌었으면 `expectedAmount` 가 705 로 막는다.
 * 잠금 순서: 판정은 챌린지 행 → 사용자 행 오름차순, 여기는 사용자 행 오름차순만 — 순환이 없다.
 *
 * ## 🔴 미확정 "보냈어요" 가 방향과 무관하게 쌍당 1건이다 — 방향이 뒤집힌 낡은 행 처리 방식
 *
 * `uq_point_settlements_open_pair` 가 LEAST/GREATEST 로 묶어, 내가 줄 쪽일 때 보낸 미확정 행이 판 결과로 장부 방향이
 * 뒤집힌 뒤에도 남아 있으면 상대가 새로 "보냈어요" 할 자리를 막는다. 그래서:
 * - **읽기**(§1·§2·§4 금액): [FriendLedger.validOpen] 이 지금 방향과 맞는 행만 인정한다 — 낡은 행은 `sentAmount` 로 나가지 않는다.
 * - **보냈어요**(§3): 쌍의 미확정 행이 있으면 **그 행을 덮어쓴다** — 보낸 사람·받는 사람·금액·시각을 지금 값으로 갱신한다
 *   (방향이 뒤집힌 낡은 행이면 payer/receiver 가 바뀐다). 같은 방향·같은 금액이면 그대로 두고 알림도 다시 보내지 않는다.
 * - **받았어요**(§4): 지금 방향과 맞는 행은 확정 처리(confirmed_at + 확정 금액). 방향이 뒤집힌 낡은 행은 **삭제**하고
 *   "보냈어요 없이 확정" 행(sent_at NULL)을 새로 쓴다 — 확정으로 남기면 일어나지 않은 송금이 이력이 된다.
 */
@Service
class LedgerService(
    private val pointRepository: PointRepository,
    private val settlementRepository: LedgerSettlementRepository,
    private val userRepository: UserRepository,
    private val challengeRepository: ChallengeRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val clock: Clock,
) {

    private val log = LoggerFactory.getLogger(LedgerService::class.java)

    // ─── §1 장부 목록 ─────────────────────────────────────────────

    /**
     * 친구별 장부 목록 — 0 이 아닌 쌍만, 서버 정렬([FriendLedger.LIST_ORDER]). 친구 관계가 끊긴 상대도 장부가 0 이 아니면 나온다.
     * 쿼리: 뷰 1 + 미확정 정산 1 + 사용자 1 + 내 잔액 1(`pointsAfterConfirm` — 항목마다 "이 친구 것만 확정하면" 기준).
     */
    @Transactional(readOnly = true)
    fun list(me: Long): LedgerListView {
        val balances = pointRepository.friendBalancesOf(me).filterValues { it != 0L }
        if (balances.isEmpty()) return LedgerListView(receivableTotal = 0, payableTotal = 0, items = emptyList())

        val openByFriend: Map<Long, LedgerSettlement> = settlementRepository.findOpenInvolving(me)
            .associateBy { if (it.payerId == me) it.receiverId else it.payerId }
        val users = userRepository.findAllByIds(balances.keys)
        val myPoints = myPoints(me)

        val ledgers = balances.map { (friendId, balance) -> FriendLedger.of(me, friendId, balance, openByFriend[friendId], myPoints) }
            .sortedWith(FriendLedger.LIST_ORDER)
        return LedgerListView(
            receivableTotal = balances.values.filter { it > 0 }.sum(),
            payableTotal = balances.values.filter { it < 0 }.sumOf { -it },
            items = ledgers.map { LedgerItemView(friend = personOf(it.friendId, users[it.friendId]), ledger = it) },
        )
    }

    // ─── §2 친구별 장부 ───────────────────────────────────────────

    /**
     * 친구 한 명과의 장부 + 내역(커서 ADR-0014). 장부가 한 번도 없는 상대도 빈 장부 200 이다.
     *
     * 내역 = 이 친구가 상대방인 **내** 원장 행, id 내림차순 — 행들의 합이 곧 `balance` 다. 한 판의 한 쌍 흐름은 원장 1행이라
     * (V19 `uq_point_ledger_transfer`) "한 판 = 한 줄" 이 별도 묶음 없이 성립한다.
     *
     * @param size 1~50 (컨트롤러가 검증한다)
     */
    @Transactional(readOnly = true)
    fun friendLedger(me: Long, friendId: Long, nextLedgerEntryId: Long?, size: Int): FriendLedgerPageView {
        val friend = requireCounterparty(me, friendId)
        val balance = pointRepository.friendBalance(me, friendId)
        val ledger = FriendLedger.of(me, friendId, balance, settlementRepository.findOpenBetween(me, friendId), myPoints(me))

        // 🔴 size + 1 — 초과분 1건이 "다음 페이지가 있다" 다(FriendRecordService 와 같은 방식).
        val rows = pointRepository.findFriendLedgerPage(me, friendId, nextLedgerEntryId, size + 1)
        val hasMore = rows.size > size
        val page = rows.take(size)

        // 판 행의 챌린지 — 페이지 안의 서로 다른 판만(최대 50).
        val challenges: Map<Long, Challenge> = page.mapNotNull { it.challengeId }.distinct()
            .mapNotNull { id -> challengeRepository.findById(id)?.let { id to it } }
            .toMap()

        return FriendLedgerPageView(
            friend = personOf(friendId, friend),
            ledger = ledger,
            entries = page.map { entryOf(me, it, challenges) },
            nextLedgerEntryId = if (hasMore) rows[size].id ?: error("영속 원장 행의 id 는 null 일 수 없다") else null,
        )
    }

    // ─── §3 보냈어요 ──────────────────────────────────────────────

    /**
     * 줄 돈이 있는 쪽이 "보냈어요" — 그 시점 줄 돈 전액(L8)을 기록하고 상대에게 [NotificationType.SETTLEMENT_SENT].
     *
     * 미확정이 이미 있으면: 같은 방향·같은 금액 → 200 그대로(알림 없음) / 그 밖(금액이 바뀜·방향이 뒤집힌 낡은 행) → 덮어쓰기 + 재알림.
     *
     * @throws SnackbarException 줄 돈이 없으면(0 또는 받을 돈) 700
     */
    @Transactional
    fun markSent(me: Long, friendId: Long): SettlementStateView {
        requireCounterparty(me, friendId)
        pointRepository.lockUsers(listOf(me, friendId))

        val balance = pointRepository.friendBalance(me, friendId)
        if (balance >= 0) throw SnackbarException(MSG_NOTHING_TO_SEND)
        val amount = -balance

        val open = settlementRepository.findOpenBetween(me, friendId)
        if (open != null && open.payerId == me && open.amount == amount) {
            // 같은 금액 재전송 — 중복 알림 방지(계약 §3). 기존 기록 그대로.
            return SettlementStateView(balance = balance, sentAmount = open.amount, sentAt = open.sentAt)
        }

        val now = LocalDateTime.now(clock)
        val saved = settlementRepository.save(
            (open ?: LedgerSettlement(id = null, payerId = me, receiverId = friendId, amount = amount, sentAt = now, confirmedAt = null))
                .copy(payerId = me, receiverId = friendId, amount = amount, sentAt = now),
        )
        eventPublisher.publishEvent(
            SettlementNotificationEvent(recipientId = friendId, actorId = me, type = NotificationType.SETTLEMENT_SENT, amount = amount),
        )
        log.info(
            "정산 보냈어요: payer={}, receiver={}, amount={}, {}",
            me, friendId, amount, if (open == null) "신규" else "덮어쓰기(이전 payer=${open.payerId}, amount=${open.amount})",
        )
        return SettlementStateView(balance = balance, sentAmount = saved.amount, sentAt = saved.sentAt)
    }

    // ─── §4 받았어요 ──────────────────────────────────────────────

    /**
     * 받을 돈이 있는 쪽이 "받았어요" — L8·L9 금액([FriendLedger.of] `confirmAmount`)으로 확정.
     *
     * 성공하면 같은 트랜잭션에서: 원장 `SETTLE` 두 줄(받은 사람 −m / 준 사람 +m, 상대방 서로) → 양쪽 잔액 원복(L10) →
     * 미확정 정산 확정 처리 → 상대에게 [NotificationType.SETTLEMENT_CONFIRMED].
     *
     * 검사 순서: 상대 → `expectedAmount` 형식(700) → 잠금 → 받을 돈 없음(700) → 금액 불일치(705).
     *
     * 🔴 L19 — 받은 사람의 −m 은 **잔액 조건 없이** 쓴다([PointRepository.debitSettleReceiver], 이 시스템에서 잔액을 0 이상에서
     * 음수로 내릴 수 있는 유일한 호출). 받을 돈으로 늘어난 한도(L3)를 이미 판돈·패배로 쓴 경우(예: 받을 30,000 · 줄 100,000 ·
     * 묶인 20,000 → 잔액 10,000 → 확정 후 −20,000)에도 확정한다 — 실제 돈은 이미 오갔다(장부는 사실을 기록한다). 음수인 동안은
     * 새 포인트 판이 `BET_LOCK` 조건부 차감으로 막히고(신청 700·수락 705·`canBet` false), 진행 판 종료·줄 돈 정산으로 회복된다.
     *
     * @throws SnackbarException 700 — 상대 없음 · expectedAmount 없음/1 미만 · 받을 돈 없음
     * @throws OneButtonDialogException 705 — 금액이 바뀜
     */
    @Transactional
    fun confirm(me: Long, friendId: Long, expectedAmount: Long?): ConfirmResultView {
        requireCounterparty(me, friendId)
        if (expectedAmount == null || expectedAmount < 1) throw SnackbarException(MSG_EXPECTED_AMOUNT_INVALID)
        pointRepository.lockUsers(listOf(me, friendId))

        val balance = pointRepository.friendBalance(me, friendId)
        if (balance <= 0) throw SnackbarException(MSG_NOTHING_TO_RECEIVE)
        val open = settlementRepository.findOpenBetween(me, friendId)
        val m = checkNotNull(FriendLedger.of(me, friendId, balance, open, myPoints(me)).confirmAmount) { "받을 돈이 있으면 confirmAmount 가 있다" }
        if (expectedAmount != m) throw OneButtonDialogException(MSG_AMOUNT_CHANGED)

        val now = LocalDateTime.now(clock)
        check(pointRepository.debitSettleReceiver(me, friendId, m, now)) {
            "정산 확정(받은 사람 −m) 실패 — 사용자 행이 없다 (userId=$me)"
        }
        check(pointRepository.change(friendId, null, PointReason.SETTLE, m, now, counterpartyUserId = me)) {
            "정산 확정(준 사람 +m) 실패 — 사용자 행이 없다 (userId=$friendId)"
        }

        val valid = FriendLedger.validOpen(me, friendId, balance, open)
        if (valid != null) {
            settlementRepository.save(valid.copy(amount = m, confirmedAt = now))
        } else {
            // 방향이 뒤집힌 낡은 미확정 행 정리(클래스 KDoc) → "보냈어요 없이 확정" 행.
            open?.id?.let { settlementRepository.deleteById(it) }
            settlementRepository.save(
                LedgerSettlement(id = null, payerId = friendId, receiverId = me, amount = m, sentAt = null, confirmedAt = now),
            )
        }
        eventPublisher.publishEvent(
            SettlementNotificationEvent(recipientId = friendId, actorId = me, type = NotificationType.SETTLEMENT_CONFIRMED, amount = m),
        )
        val pointsNow = myPoints(me)
        log.info("정산 확정: receiver={}, payer={}, amount={}, 남은 장부={}, 받은 사람 잔액={}", me, friendId, m, balance - m, pointsNow)

        val after = FriendLedger.of(me, friendId, balance - m, null, pointsNow)
        return ConfirmResultView(
            settledAmount = m,
            balance = after.balance,
            confirmAmount = after.confirmAmount,
            pointsAfterConfirm = after.pointsAfterConfirm,
        )
    }

    // ─── helpers ─────────────────────────────────────────────────

    /** 내 포인트 잔액(L19 — 음수일 수 있다). 인증된 사용자라 행이 있다. */
    private fun myPoints(me: Long): Long =
        checkNotNull(pointRepository.balanceOf(me)) { "인증된 사용자의 잔액 행이 없다 (userId=$me)" }

    /** 상대 — 나 자신·없는 사용자면 700. 탈퇴자도 장부 상대다(익명화 닉네임 그대로, 계약 §0). */
    private fun requireCounterparty(me: Long, friendId: Long): User? {
        if (friendId == me) throw SnackbarException(MSG_COUNTERPARTY_NOT_FOUND)
        return userRepository.findById(friendId) ?: throw SnackbarException(MSG_COUNTERPARTY_NOT_FOUND)
    }

    private fun entryOf(me: Long, e: PointLedgerEntry, challenges: Map<Long, Challenge>): LedgerEntryView {
        val type = when (e.reason) {
            PointReason.BET_TRANSFER -> LedgerEntryType.CHALLENGE
            PointReason.SETTLE -> LedgerEntryType.SETTLE
            PointReason.FORFEIT -> LedgerEntryType.FORFEIT
            else -> error("상대방이 있는 원장 사유가 아니다: ${e.reason} (id=${e.id})")
        }
        val challenge = if (type == LedgerEntryType.CHALLENGE) {
            val cid = checkNotNull(e.challengeId) { "BET_TRANSFER 는 challengeId 가 있다 (id=${e.id})" }
            val c = checkNotNull(challenges[cid]) { "정산된 판은 지워지지 않는다(COMPLETED) — 챌린지 없음 (challengeId=$cid)" }
            val mine = checkNotNull(c.participantOf(me)) { "흐름 행의 주인은 참가자다 (challengeId=$cid, userId=$me)" }
            LedgerChallengeView(
                challengeId = cid,
                // design 결정 — 내 미션 그대로(자르지 않는다).
                title = mine.mission.orEmpty(),
                challengeDate = c.challengeDate,
                betPoint = checkNotNull((c.bet as? Bet.Point)?.amount) { "흐름 행은 포인트 판에만 있다 (challengeId=$cid)" },
                myOutcome = checkNotNull(mine.outcome) { "정산된 판의 서명자 outcome 은 있다 (challengeId=$cid)" },
            )
        } else {
            null
        }
        return LedgerEntryView(
            ledgerEntryId = e.id ?: error("영속 원장 행의 id 는 null 일 수 없다"),
            type = type,
            amount = e.amount,
            createdAt = e.createdAt,
            challenge = challenge,
        )
    }

    private fun personOf(userId: Long, user: User?): LedgerPersonView = LedgerPersonView(
        userId = userId,
        nickname = user?.nickname ?: UNKNOWN_NICKNAME,
        profileImageUrl = user?.profileImageUrl,
    )

    companion object {
        private const val UNKNOWN_NICKNAME = "(알 수 없음)"

        // ── 사용자 노출 문구 (point-ledger 계약 §2~§4. 변경 시 계약 + 테스트 동시 수정) ──
        const val MSG_COUNTERPARTY_NOT_FOUND = "상대를 찾을 수 없어요"
        const val MSG_NOTHING_TO_SEND = "보낼 돈이 없어요"
        const val MSG_NOTHING_TO_RECEIVE = "받을 돈이 없어요"
        const val MSG_AMOUNT_CHANGED = "금액이 바뀌었어요. 다시 확인해 주세요"

        /** 🟡 계약이 문구를 정하지 않았다(§4 "expectedAmount 없음·1 미만 → 700") — backend 초안. */
        const val MSG_EXPECTED_AMOUNT_INVALID = "확인할 금액을 다시 확인해 주세요"

    }
}

/** §1 목록. 합계는 0 이상. */
data class LedgerListView(
    val receivableTotal: Long,
    val payableTotal: Long,
    val items: List<LedgerItemView>,
)

data class LedgerItemView(
    val friend: LedgerPersonView,
    val ledger: FriendLedger,
)

/** 계약 §0 `friend` 객체 — 탈퇴자는 익명화 닉네임 그대로. */
data class LedgerPersonView(
    val userId: Long,
    val nickname: String,
    val profileImageUrl: String?,
)

/** §2 친구별 장부 한 페이지. */
data class FriendLedgerPageView(
    val friend: LedgerPersonView,
    val ledger: FriendLedger,
    val entries: List<LedgerEntryView>,
    /** 다음 페이지 첫 항목의 id. 끝이면 null. */
    val nextLedgerEntryId: Long?,
) {
    /** 🔴 불변식 `isPageEnd == (nextLedgerEntryId == null)` — 저장하지 않고 파생한다(ADR-0014). */
    val isPageEnd: Boolean get() = nextLedgerEntryId == null
}

enum class LedgerEntryType { CHALLENGE, SETTLE, FORFEIT }

data class LedgerEntryView(
    val ledgerEntryId: Long,
    val type: LedgerEntryType,
    /** 내 관점 ±. */
    val amount: Long,
    val createdAt: LocalDateTime,
    /** CHALLENGE 일 때만. */
    val challenge: LedgerChallengeView?,
)

data class LedgerChallengeView(
    val challengeId: Long,
    /** 내 미션 그대로. */
    val title: String,
    val challengeDate: LocalDate,
    val betPoint: Long,
    /** non-null — 종료된 판에 서명해 정산된 행만 있다. */
    val myOutcome: Outcome,
)

/** §3 응답 — 내 관점. */
data class SettlementStateView(
    val balance: Long,
    val sentAmount: Long?,
    val sentAt: LocalDateTime?,
)

/**
 * §4 응답 — 확정 **뒤** 상태. `sentAmount`·`sentAt` 은 언제나 null(확정으로 닫혔다).
 * [pointsAfterConfirm] 은 다음 확정 기준([confirmAmount] 와 같은 null 규칙) — 지금(확정 뒤) 잔액 − 다음 confirmAmount.
 */
data class ConfirmResultView(
    val settledAmount: Long,
    val balance: Long,
    val confirmAmount: Long?,
    val pointsAfterConfirm: Long?,
)
