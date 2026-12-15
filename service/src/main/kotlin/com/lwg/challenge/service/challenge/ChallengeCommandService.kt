package com.lwg.challenge.service.challenge

import com.lwg.challenge.core.challenge.ChallengeSchedule
import com.lwg.challenge.core.challenge.KstDeadlineCalculator
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.BetType
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ChallengeResponses
import com.lwg.challenge.domain.challenge.Participant
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.challenge.ParticipantRole
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.contract.Contract
import com.lwg.challenge.domain.contract.ContractRepository
import com.lwg.challenge.domain.contract.SignatureValidator
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.domain.friend.FriendshipRepository
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.notification.NotificationMessages.GroupNotice
import com.lwg.challenge.domain.notification.NotificationType
import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserRepository
import com.lwg.challenge.domain.user.UserStatus
import com.lwg.challenge.domain.verification.Verification
import com.lwg.challenge.domain.verification.VerificationRepository
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.service.notification.ChallengeNotificationEvent
import com.lwg.challenge.service.point.PointService
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeParseException

/**
 * 챌린지 신청 / 수락 / 거절 / 지금 시작 / 취소 비즈니스 로직 (challenge-create T-B3, group-challenge T-B2).
 *
 * 그룹(N명)부터 수락·거절은 *"응답 하나"* 이고, 응답 뒤 상태는 [ChallengeResponses.settle] 한 곳이 정한다
 * (계약 §0.5) — 1:1 의 "수락 = 시작, 거절 = 파기" 는 그 함수의 N=2 다.
 *
 * 읽기 전용 조회는 [ActiveChallengeService] (home-feed) 가 담당하고, 이 서비스는 **쓰기 + 받은 도전장 목록**만 다룬다.
 *
 * ## 시간 축 (ADR-0010)
 * `challenges.deadline` / `created_at` 은 timezone 없는 `TIMESTAMP` 이고 프로젝트 전체가 이를 **KST 로 간주**한다.
 * 챌린지의 "하루" 도 KST 로 끊으므로 **축이 하나뿐이고 변환이 없다.**
 * 주입된 [Clock] 이 KST 라 `LocalDateTime.now(clock)` 이 곧 저장 값이다.
 *
 * ## 에러 코드
 * api-contract 확정 배분:
 * - **700 (스낵바)** — 사용자가 입력을 고치면 되는 것 + 권한 위반
 * - **705 (단일버튼 다이얼로그)** — "목록이 이미 낡았다" 는 신호 (없음 / 이미 처리됨 / 마감 경과)
 *
 * 모바일은 현재 code 를 소비하지 못하고 `message` 만 받으므로(계약 "공통 규약" 절),
 * **여기 있는 모든 메시지 문자열은 그대로 사용자에게 노출되는 UI 텍스트다.** 문구를 바꾸면 계약 위반이다.
 */
@Service
class ChallengeCommandService(
    private val challengeRepository: ChallengeRepository,
    private val friendshipRepository: FriendshipRepository,
    private val userRepository: UserRepository,
    private val verificationRepository: VerificationRepository,
    private val contractRepository: ContractRepository,
    private val clock: Clock,
    /**
     * 알림 이벤트 발행 (push-fcm T-B5).
     *
     * 🔴 **여기서 발송하지 않고 이벤트만 던진다.** 발송을 이 트랜잭션에 묶으면 FCM 실패가
     * 챌린지 생성·수락·거절을 롤백시킨다 — *"알림이 안 갔다"* 는 불편이지만 *"챌린지가 안 걸렸다"* 는
     * 기능 실패다 (계약 §0.3). `NotificationDispatcher` 가 `AFTER_COMMIT` 으로 받는다.
     */
    private val eventPublisher: ApplicationEventPublisher,
    /**
     * 판돈 차감·환불 (point-bet). 🔴 이 서비스의 트랜잭션 안에서만 부른다(`MANDATORY`) — 상태 전이와 포인트 이동이
     * 같은 트랜잭션이어야 한다(계약 백엔드측 주의사항).
     */
    private val pointService: PointService,
) {

    // ─── 1. 신청 ─────────────────────────────────────────────────

    /**
     * 친구 1~4명에게 챌린지를 신청한다(G7). `PENDING` row 1건 + 참가자 행(신청자 → 초대 순) + 계약서.
     *
     * 검증 순서는 **싼 것 → 비싼 것**: 초대 목록 모양(무비용) → 규칙·길이·서명·마감 날짜(무비용) →
     * 상대 존재(1 쿼리) → 친구 여부(사람당 1 쿼리). 앞에서 걸리면 뒤 쿼리를 아예 안 친다.
     *
     * 🔴 **중복 검사가 없다** — 같은 친구(들)·같은 마감일로 여러 판을 걸 수 있다(결정 G12).
     *
     * @param opponentIds 초대 순서 그대로 참가자 순서가 된다(계약 §0.4).
     * @param challengeDate 마감 날짜 원문(`yyyy-MM-dd`). 파싱도 여기서 한다 — [parseSelectableDate].
     * @param betType 내기 종류 원문(`TEXT`/`POINT`, point-bet 계약 §2). 잘못된 값도 계약 문구(700)로 거부하려고
     *   원문으로 받는다. [betContent]·[betPoint] 는 키 누락과 명시적 null 이 같다.
     *
     * ## 🔴 검사 순서 = 계약 §2 에러 표 순서
     * 초대 목록 → 내기 종류 → 내기 조합 → 미션 길이 → TEXT 내기 길이 → POINT 금액 → 서명 → 날짜 →
     * 사용자·친구 → 초대자끼리 친구(point-ledger L14, POINT ∧ 3명 이상) → 초대자 잔액(N7 §2, POINT 만) → **신청자 잔액(마지막)**. 잔액이 마지막인 이유: 입력·권한 문제로 거부될
     * 요청이 사용자 행을 잠그지 않게. 초대 목록 모양과 사용자·친구 검사는 [betEligibility] 와 같은 함수다
     * ([requireInviteeShape]·[loadInvitees]) — 조회와 생성이 같은 검사·같은 문구·같은 순서를 쓴다(N7 계약 §1).
     * 잔액 검사와 차감은 한 문장이고(조건부 UPDATE), 실패하면 트랜잭션 롤백으로 챌린지·참가자 행이 사라지며
     * 알림은 `AFTER_COMMIT` 이라 나가지 않는다.
     */
    @Transactional
    fun create(
        me: Long,
        opponentIds: List<Long>,
        myMission: String,
        betType: String?,
        betContent: String?,
        betPoint: Long?,
        challengeDate: String,
        signature: String,
    ): Challenge {
        requireInviteeShape(me, opponentIds)

        val type = BetType.entries.firstOrNull { it.name == betType } ?: throw SnackbarException(MSG_BET_TYPE_INVALID)
        // POINT 에서 빈 문자열 betContent 도 "있음" 이다 — null 로 보지 않는다(계약 §2).
        val mismatched = when (type) {
            BetType.TEXT -> betPoint != null
            BetType.POINT -> betContent != null
        }
        if (mismatched) throw SnackbarException(MSG_BET_MISMATCH)

        val mission = requireLength(myMission, MSG_MISSION_LENGTH)
        val bet: Bet = when (type) {
            // null 도 기존과 같은 길이 문구다.
            BetType.TEXT -> Bet.Text(requireLength(betContent.orEmpty(), MSG_BET_LENGTH))
            BetType.POINT -> {
                if (betPoint == null || betPoint < 1) throw SnackbarException(MSG_BET_POINT_INVALID)
                Bet.Point(betPoint)
            }
        }
        // 서명 검증은 DB 를 치기 전에 — 입력 문제로 거부될 요청에 쿼리 비용을 쓰지 않는다.
        SignatureValidator.validate(signature)

        // 🔴 `now` 는 여기서 한 번만 읽는다 — 범위 판정·환산·createdAt 이 같은 순간을 본다.
        val now: LocalDateTime = nowKst()
        val schedule: ChallengeSchedule = KstDeadlineCalculator.scheduleFor(parseSelectableDate(challengeDate, now))

        val users = loadInvitees(me, opponentIds)

        // point-ledger L14 — POINT + 3명 이상이면 초대자끼리도 서로 친구여야 한다. `친구 아님`(신청자와) 다음, 초대자 잔액 앞.
        //    bet-eligibility 의 nonFriendPairs 와 같은 함수([nonFriendPairs]) — 문구는 초대 순 첫 쌍만.
        if (bet is Bet.Point) {
            nonFriendPairs(opponentIds).firstOrNull()?.let { (a, b) ->
                throw SnackbarException(nonFriendPairMessage(users[a]?.nickname ?: UNKNOWN_NICKNAME, users[b]?.nickname ?: UNKNOWN_NICKNAME))
            }
        }

        // N7 §2 — 초대자 잔액. 친구 검사 다음, 신청자 차감 앞(동시에 부족하면 초대자 문구). INSERT 전이라 거부되면
        //    챌린지·계약서·알림·원장이 하나도 생기지 않는다. 잠그지 않는다(조회) — 이후 변동은 수락의 705 가 막는다.
        if (bet is Bet.Point) requireInviteesCanAfford(opponentIds, bet.amount, users)

        val toInsert = Challenge(
            id = null,
            participants = listOf(
                Participant(
                    userId = me,
                    role = ParticipantRole.CHALLENGER,
                    mission = mission,
                    // 🔴 신청 = 신청자의 서명. 계약서와 같은 트랜잭션이다.
                    signatureData = signature,
                    signedAt = now,
                    rejected = false,
                    outcome = null,
                    forfeited = false,
                ),
            ) + opponentIds.map { Participant.invited(it) },
            bet = bet,
            challengeDate = schedule.challengeDate,
            deadline = schedule.deadline,
            status = ChallengeStatus.PENDING,
            createdAt = now,
            completedAt = null,
        )

        val created = challengeRepository.saveAndFlush(toInsert)
        val challengeId = created.requiredId()

        // 🔴 잔액 검사 = 차감(한 문장). 모든 입력·권한 검사 뒤 마지막이다(계약 §2). 원장이 challengeId 를 가리키므로
        //    INSERT 로 id 를 얻은 직후다. 부족하면 던지고 → 롤백으로 챌린지·참가자 행이 사라진다.
        if (bet is Bet.Point && !pointService.lockStake(challengeId, bet, me, now)) {
            throw SnackbarException(MSG_POINT_INSUFFICIENT)
        }

        // 🔴 계약서를 같은 트랜잭션에서 만든다 — isFinalized=false.
        // 챌린지는 있는데 계약서가 없는 상태가 생기면 초대받은 사람이 맹세 화면에서 볼 게 없다.
        contractRepository.save(
            Contract(
                id = null,
                challengeId = challengeId,
                content = renderContract(created, users),
                isFinalized = false,
                createdAt = now,
            ),
        )

        val group = if (created.isGroup()) GroupNotice.Invited(created.participants.size) else null
        opponentIds.forEach { publishNotification(it, me, NotificationType.CHALLENGE_REQUEST, challengeId, group) }

        return created
    }

    // ─── 1-1. 걸 수 있는지 (notification-landing N7 §1) ───────────────

    /**
     * 초대하려는 친구마다 "현재 잔액 ≥ [betPoint]" 인지 (`GET /challenges/bet-eligibility`).
     *
     * 🔴 검사는 생성([create])과 **같은 함수·같은 문구·같은 순서**다(계약 §1 에러 표): 금액 → 초대 목록 비었음 →
     * [requireInviteeShape](인원·중복·자기 자신) → [loadInvitees](없는·비활성 사용자 → 친구 아님) → 잔액 판정.
     * 친구가 아니거나 없는 사용자가 하나라도 있으면 700 으로 끝나 `canBet` 을 하나도 내리지 않는다(잔액 정보 누설 방지).
     *
     * 잔액은 잠그지 않는다(조회). 숫자는 이 서비스 밖으로 나가지 않는다 — 결과는 불리언뿐이다(계약 §0).
     *
     * @param betPoint 파싱된 금액. 없음·정수 아님은 컨트롤러가 null 로 넘긴다 → 1 미만과 같은 문구.
     * @param userIds 파싱된 초대 목록. 없음·숫자 아님은 컨트롤러가 null 로 넘긴다 → 빈 목록과 같은 문구.
     * @return items 는 [userIds] 순서 그대로, 같은 개수.
     */
    @Transactional(readOnly = true)
    fun betEligibility(me: Long, betPoint: Long?, userIds: List<Long>?): BetEligibilityView {
        if (betPoint == null || betPoint < 1) throw SnackbarException(MSG_BET_POINT_INVALID)
        val invitees = userIds.orEmpty()
        requireInviteeShape(me, invitees)
        loadInvitees(me, invitees)

        val affordable = pointService.canAfford(invitees, betPoint)
        return BetEligibilityView(
            betPoint = betPoint,
            items = invitees.map { BetEligibilityItemView(userId = it, canBet = affordable.getValue(it)) },
            // point-ledger L14 — 생성 검사와 같은 함수. 요청 userIds 안의 쌍만(신청자 제외), 2명 이상일 때만 계산.
            nonFriendPairs = nonFriendPairs(invitees),
        )
    }

    // ─── 2. 목록 ─────────────────────────────────────────────────

    /**
     * 받은 도전장 — 내가 아직 응답하지 않은 초대 + `PENDING` + 마감 미경과, `created_at DESC`. 없으면 빈 리스트.
     *
     * 마감 지난 row 는 DB 에서 `PENDING` 인 채로 남고 응답에서만 빠진다 (lazy expiry).
     * 사람 정보는 목록 전체를 한 번에 조회한다(챌린지 수와 무관하게 쿼리 1회).
     */
    @Transactional(readOnly = true)
    fun listReceived(me: Long): List<ReceivedChallengeView> {
        val challenges = challengeRepository.findReceivedPending(me, nowKst())
        val users = usersOf(challenges)
        return challenges.map { c ->
            val challenger = c.challenger
            ReceivedChallengeView(
                challengeId = c.requiredId(),
                challenger = personOf(challenger, users),
                challengerMission = checkNotNull(challenger.mission) { "신청자 미션은 신청 시점에 채워진다 (challengeId=${c.id})" },
                bet = c.bet,
                challengeDate = c.challengeDate,
                deadline = c.deadline,
                createdAt = c.createdAt,
                participantCount = c.participants.count { !it.rejected },
                // 신청자·나·거절자를 뺀 다른 초대자 (계약 §9).
                members = c.participants
                    .filter { it.role == ParticipantRole.OPPONENT && it.userId != me && !it.rejected }
                    .map { MemberView(person = personOf(it, users), isChallenger = false, response = it.response) },
            )
        }
    }

    /**
     * 시작 대기 (G19·G20) — 내가 서명한 `PENDING` + 마감 미경과, `id DESC`. 1:1 보낸 도전장 포함.
     * `canStartNow` 는 상세와 같은 함수(`ChallengeResponses.canStartNow`)의 값이다.
     */
    @Transactional(readOnly = true)
    fun listWaiting(me: Long): List<WaitingChallengeView> {
        val now = nowKst()
        val challenges = challengeRepository.findWaitingByUser(me, now)
        val users = usersOf(challenges)
        return challenges.map { c ->
            WaitingChallengeView(
                challengeId = c.requiredId(),
                sentByMe = c.challengerId == me,
                canStartNow = ChallengeResponses.canStartNow(c, me, now),
                myMission = checkNotNull(c.participantOf(me)?.mission) { "서명한 참가자의 미션은 채워져 있다 (challengeId=${c.id})" },
                bet = c.bet,
                deadline = c.deadline,
                members = c.orderedFor(me).drop(1).map {
                    MemberView(person = personOf(it, users), isChallenger = it.role == ParticipantRole.CHALLENGER, response = it.response)
                },
            )
        }
    }

    // ─── 3. 수락 ─────────────────────────────────────────────────

    /**
     * 받은 도전장을 수락(= 서명)하고 본인 미션을 입력한다. **마지막 응답이면 그 자리에서 시작한다**(계약 §0.5).
     *
     * 시작하면 같은 트랜잭션에서 계약서 확정 + `SIGNED` 전원의 인증 행 `PENDING` 생성. 시작하지 않으면 계약서 본문만
     * 다시 렌더한다(서명한 미션이 채워진다).
     *
     * @return 저장된 챌린지. `status` 가 `PENDING`(대기) 또는 `IN_PROGRESS`(시작)다.
     */
    @Transactional
    fun accept(me: Long, challengeId: Long, myMission: String, signature: String): Challenge {
        val challenge = loadForResponse(challengeId, me)
        val mission = requireLength(myMission, MSG_MISSION_LENGTH)
        SignatureValidator.validate(signature)

        val signedAt = nowKst()
        // 🔴 차감이 서명 기록보다 먼저다 — 부족하면 서명 미기록·잔액 불변으로 끝난다(계약 §4, 705).
        //    챌린지 행은 loadForResponse 가 이미 잠갔다 → 사용자 행(조건부 UPDATE) 순서(계획 D5).
        val bet = challenge.bet
        if (bet is Bet.Point && !pointService.lockStake(challengeId, bet, me, signedAt)) {
            throw OneButtonDialogException(MSG_POINT_INSUFFICIENT)
        }
        val signedChallenge = challenge.updateParticipant(me) {
            it.copy(mission = mission, signatureData = signature, signedAt = signedAt)
        }
        val settled = settle(signedChallenge, actor = me)

        val started = settled.status == ChallengeStatus.IN_PROGRESS
        val group = when {
            !settled.isGroup() -> null
            started -> GroupNotice.ResponseStarted(settled.signed.size)
            else -> GroupNotice.SignedWaiting
        }
        notifyOthers(settled, actor = me, type = NotificationType.CHALLENGE_ACCEPTED, group = group)
        return settled
    }

    // ─── 4. 거절 ─────────────────────────────────────────────────

    /**
     * 받은 도전장을 거절한다 — row 는 보존한다. 나만 빠지고, 내가 마지막 응답이면 남은 서명자로 시작하거나
     * (2명 이상) 파기된다(계약 §0.5, G29 — 거절 규칙 고정). 1:1 거절은 곧 파기다.
     */
    @Transactional
    fun reject(me: Long, challengeId: Long): Challenge {
        val challenge = loadForResponse(challengeId, me)
        val settled = settle(challenge.updateParticipant(me) { it.copy(rejected = true) }, actor = me)

        val group = when {
            !settled.isGroup() -> null
            settled.status == ChallengeStatus.IN_PROGRESS -> GroupNotice.ResponseStarted(settled.signed.size)
            // 나만 빠졌거나, 마지막 거절로 서명 2명 미만이 되어 파기 — 둘 다 "도망쳤다" 그대로다.
            // G29 — `GroupNotice.RejectedCanceled`(규칙 파기 문구)는 만들지 않는다. 문구 정의(NotificationMessages)는
            // 그룹 알림 문구 사용자 확인 대기라 손대지 않고 도달 불가 분기로 남긴다.
            else -> null
        }
        notifyOthers(settled, actor = me, type = NotificationType.CHALLENGE_REJECTED, group = group)
        return settled
    }

    // ─── 5. 지금 시작 (G9) ────────────────────────────────────────

    /**
     * 신청자가 기다리지 않고 시작한다. 아직 응답하지 않은 사람은 **거절 처리**된다(G9 — 계약서 규칙 문장이
     * 그것까지 말한다, G23②). 되돌릴 수 없다.
     *
     * 🔴 가능 조건을 여기 다시 쓰지 않는다 — 상세의 버튼과 같은 [ChallengeResponses.canStartNow] 를 부른다.
     * 그 전 검사(권한 → 상태 → 마감)는 *"왜 안 되는가"* 를 사용자에게 말하기 위해서다.
     */
    @Transactional
    fun startNow(me: Long, challengeId: Long): Challenge {
        // 🔴 트랜잭션의 첫 문장 — 마지막 수락과 지금 시작이 겹쳐도 시작은 한 번이다(`findByIdForUpdate` KDoc).
        val challenge = challengeRepository.findByIdForUpdate(challengeId)
            ?: throw OneButtonDialogException(MSG_NOT_FOUND)
        if (challenge.participantOf(me) == null) throw SnackbarException(MSG_NOT_MINE)
        if (challenge.challengerId != me) throw SnackbarException(MSG_NOT_CHALLENGER)
        if (challenge.status != ChallengeStatus.PENDING) throw OneButtonDialogException(MSG_ALREADY_HANDLED)
        val now = nowKst()
        if (KstDeadlineCalculator.isExpired(challenge.deadline, now)) throw OneButtonDialogException(MSG_EXPIRED)
        if (!ChallengeResponses.canStartNow(challenge, me, now)) throw OneButtonDialogException(MSG_CANNOT_START_NOW)

        val excluded = challenge.participants.filter { it.response == ParticipantResponse.WAITING }.map { it.userId }
        val withExcluded = excluded.fold(challenge) { c, userId -> c.updateParticipant(userId) { it.copy(rejected = true) } }
        val settled = settle(withExcluded, actor = me)
        check(settled.status == ChallengeStatus.IN_PROGRESS) {
            "지금 시작 조건을 통과했는데 시작되지 않았다 (challengeId=$challengeId, status=${settled.status})"
        }

        settled.signed.filter { it.userId != me }.forEach {
            publishNotification(it.userId, me, NotificationType.CHALLENGE_STARTED, challengeId, GroupNotice.StartedJoined(settled.signed.size))
        }
        excluded.forEach {
            publishNotification(it, me, NotificationType.CHALLENGE_STARTED, challengeId, GroupNotice.StartedExcluded)
        }
        return settled
    }

    // ─── 6. 취소 (챌린저가 보낸 PENDING 회수) ─────────────────────

    /**
     * 챌린저가 자신이 보낸 `PENDING` 챌린지를 취소한다. **물리 삭제** — 그룹이면 이미 서명한 사람이 있어도 통째로다.
     *
     * `challenge_states` 에 `CANCELED` 가 없어 새 상태 도입을 피했다 (friends 2차 요청 취소와 동일한 선택).
     * `PENDING` 이라 `verifications` 참조 row 가 아직 없으므로 FK 정리가 필요 없다.
     *
     * **마감 경과를 막지 않는다** — 마감이 지난 내 도전장을 치우는 것은 사용자에게 유익하고,
     * api-contract §5 의 에러 표에도 마감 항목이 없다.
     */
    @Transactional
    fun cancel(me: Long, challengeId: Long) {
        // 잠근다 — 그룹에서는 신청자의 취소와 누군가의 마지막 수락이 겹칠 수 있다.
        val challenge = challengeRepository.findByIdForUpdate(challengeId)
            ?: throw OneButtonDialogException(MSG_NOT_FOUND)
        if (challenge.challengerId != me) {
            throw SnackbarException(MSG_NOT_MY_SENT)
        }
        if (challenge.status != ChallengeStatus.PENDING) {
            throw OneButtonDialogException(MSG_ALREADY_HANDLED)
        }
        // 🔴 서명자 전원 환불(point-bet 계약 §5) — 삭제와 같은 트랜잭션. 원장은 챌린지 행이 지워져도 남는다(FK 없음).
        pointService.refundSigned(listOf(challenge), nowKst())
        // 🔴 contract 를 **먼저** 지운다. `contracts_challenge_id_fkey` 에 ON DELETE 절이 없어
        // 순서를 지키지 않으면 FK 위반 → HTTP 500 이다 (soul-oath api-contract §0.4).
        // CASCADE 를 쓰지 않는 이유: "무를 수 없는 약속" 이 컨셉인데 CASCADE 는 다른 이유로
        // challenge 를 지울 때도 맹세를 조용히 함께 지운다. 명시적 삭제는 코드에 순서가 보인다.
        contractRepository.deleteByChallengeId(challengeId)
        challengeRepository.deleteById(challengeId)
    }

    // ─── 내부 helper ─────────────────────────────────────────────

    /**
     * 수락/거절 공통 로드 + 검증. 순서가 의미를 만든다: **권한을 상태보다 먼저** 본다. 당사자가 아닌 사람에게
     * "이미 처리된 챌린지예요" 라고 알려주면 남의 챌린지 상태가 새어나간다.
     *
     * 🔴 잠금 조회다 — 여러 초대자가 동시에 마지막 응답을 보낼 수 있다(`findByIdForUpdate` KDoc).
     */
    private fun loadForResponse(challengeId: Long, me: Long): Challenge {
        val challenge = challengeRepository.findByIdForUpdate(challengeId)
            ?: throw OneButtonDialogException(MSG_NOT_FOUND)

        val mine = challenge.participantOf(me)
        if (mine == null || mine.role != ParticipantRole.OPPONENT) {
            throw SnackbarException(MSG_NOT_MY_RECEIVED)
        }
        if (challenge.status != ChallengeStatus.PENDING) {
            throw OneButtonDialogException(MSG_ALREADY_HANDLED)
        }
        when (mine.response) {
            // "무를 수 없다" — 서명은 재서명도 거절도 할 수 없다.
            ParticipantResponse.SIGNED -> throw OneButtonDialogException(MSG_ALREADY_OATHED)
            ParticipantResponse.REJECTED -> throw OneButtonDialogException(MSG_ALREADY_HANDLED)
            ParticipantResponse.WAITING -> Unit
        }
        if (KstDeadlineCalculator.isExpired(challenge.deadline, nowKst())) {
            throw OneButtonDialogException(MSG_EXPIRED)
        }
        return challenge
    }

    /**
     * 응답이 반영된 [challenge] 의 상태를 [ChallengeResponses.settle] 로 정하고 저장한다. 계약서도 함께 —
     * 시작이면 최종 렌더 + 확정 + 인증 행 생성, 대기면 본문만 다시 렌더, 파기면 손대지 않는다(계약 §2.3).
     *
     * 🔴 상태 규칙을 여기 쓰지 않는다 — `settle` 을 부를 뿐이다.
     */
    private fun settle(challenge: Challenge, actor: Long): Challenge {
        val challengeId = challenge.requiredId()
        val status = ChallengeResponses.settle(challenge)
        val saved = challengeRepository.save(challenge.copy(status = status))

        // 🔴 파기(REJECTED)면 계약서를 건드리지 않는다 — 1:1 거절이 계약서를 그대로 보존하던 동작이다. 파기된 맹세는
        //    마지막으로 서명된 모습 그대로 남는다(다시 렌더하면 남은 1명짜리 본문이 생긴다).
        // 🔴 파기로 끝나는 유일한 분기라 파기(대기 0명 ∧ 서명 < 2, G29)의 환불이 이 한 줄이다
        //    (point-bet 계약 §5). 수락·지금 시작은 이 분기에 닿지 않는다(수락은 서명이 늘 뿐이고, 지금 시작은 시작을 check 한다).
        if (status == ChallengeStatus.REJECTED) {
            pointService.refundSigned(listOf(saved), nowKst())
            return saved
        }

        val contract = contractRepository.findByChallengeId(challengeId)
            ?: throw OneButtonDialogException(MSG_CONTRACT_MISSING)
        if (contract.isFinalized) {
            // 위 status 가드가 먼저 막지만 2차 방어선이다 — 확정된 계약서는 다시 렌더하지 않는다.
            throw OneButtonDialogException(MSG_ALREADY_OATHED)
        }
        val users = userRepository.findAllByIds(saved.participants.map { it.userId })
        contractRepository.save(
            contract.copy(
                content = renderContract(saved, users),
                isFinalized = status == ChallengeStatus.IN_PROGRESS,
            ),
        )

        if (status == ChallengeStatus.IN_PROGRESS) {
            val createdAt = nowKst()
            // uq_verifications_challenge_user 가 중복 시작의 안전망. saveAllAndFlush 라 위반이 여기서 잡힌다.
            try {
                verificationRepository.saveAllAndFlush(saved.signed.map { pendingVerification(challengeId, it.userId, createdAt) })
            } catch (e: DataIntegrityViolationException) {
                // 트랜잭션이 롤백되어 상태 변경도 함께 되돌아간다.
                throw OneButtonDialogException(MSG_ALREADY_HANDLED)
            }
        }
        return saved
    }

    /**
     * 계약서 본문 — 거절·제외되지 않은 사람을 신청자 → 초대 순으로 (계약 §2.3).
     * 규칙 문장은 **생성 시 3명 이상**이었을 때만이다 — 사람이 빠져 2명이 돼도 서명한 규칙은 남는다.
     *
     * 🔴 머리말 날짜는 **생성일**이다 — 렌더할 때마다 날짜가 바뀌면 같은 계약서의 머리말이 렌더마다 달라진다
     * (ContractContent "머리말 날짜").
     */
    private fun renderContract(c: Challenge, users: Map<Long, User>): String = ContractContent.render(
        parties = c.participants.filter { !it.rejected }.map {
            ContractContent.Party(nickname = users[it.userId]?.nickname ?: UNKNOWN_NICKNAME, mission = it.mission)
        },
        bet = c.bet,
        challengeDate = c.challengeDate,
        oathDate = c.createdAt.toLocalDate(),
        ruleSentence = ContractContent.ruleSentenceOf(c),
    )

    /** G11 — 행동한 사람과 거절·제외된 사람을 뺀 나머지 전원. */
    private fun notifyOthers(c: Challenge, actor: Long, type: NotificationType, group: GroupNotice?) {
        c.participants.filter { it.userId != actor && !it.rejected }
            .forEach { publishNotification(it.userId, actor, type, c.requiredId(), group) }
    }

    private fun usersOf(challenges: List<Challenge>): Map<Long, User> {
        if (challenges.isEmpty()) return emptyMap()
        return userRepository.findAllByIds(challenges.flatMap { c -> c.participants.map { it.userId } }.toSet())
    }

    private fun personOf(p: Participant, users: Map<Long, User>): PersonView = PersonView(
        userId = p.userId,
        nickname = users[p.userId]?.nickname ?: UNKNOWN_NICKNAME,
        profileImageUrl = users[p.userId]?.profileImageUrl,
    )

    /**
     * 마감 날짜 원문을 파싱하고 범위를 확인한다. 실패는 전부 [MSG_DATE_OUT_OF_RANGE] 한 문구다.
     *
     * `LocalDate.parse` 는 ISO_LOCAL_DATE(ResolverStyle **STRICT**)라 `2026-02-30` 을 **거부**한다.
     * `ofPattern("yyyy-MM-dd")`(SMART)는 그 값을 `02-28` 로 바꿔 받아들이므로 쓰지 마라
     * (`CreateChallengeBody.challengeDate` 가 문자열로 받는 이유와 같다).
     *
     * 형식 오류와 범위 밖을 한 문구로 묶는 이유: 모바일은 분기하지 않고, 자정 경계로 *방금 고른
     * "오늘"* 이 과거가 된 경우에도 읽히는 문장이어야 한다(계약 §1 에러 표).
     */
    private fun parseSelectableDate(raw: String, now: LocalDateTime): LocalDate {
        val date: LocalDate = try {
            LocalDate.parse(raw)
        } catch (e: DateTimeParseException) {
            throw SnackbarException(MSG_DATE_OUT_OF_RANGE)
        }
        if (!KstDeadlineCalculator.isSelectable(date, now)) {
            throw SnackbarException(MSG_DATE_OUT_OF_RANGE)
        }
        return date
    }

    // ─── 초대 검사 (생성 §2 · 걸 수 있는지 §1 공통 — 여기 한 곳) ──────────────

    /**
     * 초대 목록 모양: 빈 목록 → 5명 이상 → 같은 id 중복 → 나 자신 포함. 무비용(쿼리 없음).
     * [create]·[betEligibility] 가 같은 함수를 쓴다 — 순서·문구를 바꾸면 두 API 가 함께 바뀐다.
     */
    private fun requireInviteeShape(me: Long, invitees: List<Long>) {
        if (invitees.isEmpty()) throw SnackbarException(MSG_OPPONENTS_EMPTY)
        if (invitees.size > MAX_INVITEES) throw SnackbarException(MSG_TOO_MANY_OPPONENTS)
        if (invitees.toSet().size != invitees.size) throw SnackbarException(MSG_DUPLICATE_OPPONENT)
        if (me in invitees) throw SnackbarException(MSG_SELF_CHALLENGE)
    }

    /**
     * 초대 대상: 없는·비활성(탈퇴 포함) 사용자 → 친구 아님. [create]·[betEligibility] 공통.
     *
     * @return 초대자 + 신청자 행 (계약서 렌더·부족 문구의 닉네임에 쓴다).
     */
    private fun loadInvitees(me: Long, invitees: List<Long>): Map<Long, User> {
        val users = userRepository.findAllByIds(invitees + me)
        // SUSPENDED / DELETED 사용자의 존재 자체를 알려주지 않는다 (friends 검색과 동일 방침).
        if (invitees.any { users[it]?.status != UserStatus.ACTIVE }) {
            throw SnackbarException(MSG_OPPONENT_NOT_FOUND)
        }
        // G8 — 전원이 **신청자와** 친구. 참가자끼리는 아니어도 된다.
        if (invitees.any { !isFriend(me, it) }) {
            throw SnackbarException(MSG_NOT_FRIEND)
        }
        return users
    }

    /**
     * N7 §2 — 초대자 중 현재 잔액 < [amount] 인 사람을 **초대 순**으로 모아 700. 판정은 [betEligibility] 의
     * `canBet` 과 같은 함수([PointService.canAfford])다.
     */
    private fun requireInviteesCanAfford(invitees: List<Long>, amount: Long, users: Map<Long, User>) {
        val affordable = pointService.canAfford(invitees, amount)
        val short = invitees.filter { affordable[it] != true }
        if (short.isNotEmpty()) {
            throw SnackbarException(inviteePointShortMessage(short.map { users[it]?.nickname ?: UNKNOWN_NICKNAME }))
        }
    }

    /**
     * point-ledger L14 — 초대자끼리 서로 친구가 **아닌** 쌍, 초대 순(`(i, j)` i < j 사전순 — A 가 먼저 초대된 쪽).
     * 초대자가 2명 미만이면 쌍이 없어 쿼리도 없다. [create](POINT 만 막는다)·[betEligibility](텍스트에도 값을 준다) 공통.
     */
    private fun nonFriendPairs(invitees: List<Long>): List<Pair<Long, Long>> {
        if (invitees.size < 2) return emptyList()
        return invitees.indices.flatMap { i ->
            (i + 1 until invitees.size).map { j -> invitees[i] to invitees[j] }
        }.filterNot { (a, b) -> isFriend(a, b) }
    }

    /** `friendships` 에 어느 방향이든 ACCEPTED row 가 있으면 친구. */
    private fun isFriend(me: Long, opponentId: Long): Boolean =
        friendshipRepository.findBetween(me, opponentId)
            .any { it.status == FriendshipStatus.ACCEPTED }

    /**
     * trim 후 1..100 자 검증. 통과하면 **trim 된 값**을 돌려준다 (저장되는 것은 trim 된 값).
     *
     * 길이는 JVM `String.length` = UTF-16 code unit 기준. 한글은 1자=1 이라 모바일의
     * `maxLength=100` 하드캡과 자동으로 일치하고, BMP 밖 이모지만 2 로 센다 (계약 명시).
     */
    private fun requireLength(raw: String, message: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_TEXT_LENGTH) {
            throw SnackbarException(message)
        }
        return trimmed
    }

    /**
     * 알림 이벤트를 발행한다. **트랜잭션 안에서 부르지만 발송은 커밋 후에 일어난다** (계약 §0.3).
     *
     * 🔴 **이 호출이 실패해도 챌린지는 성립해야 한다.** `publishEvent` 자체는 리스너를 등록만 하고
     * 즉시 실행하지 않으므로(`AFTER_COMMIT`) 여기서 FCM 이나 DB 를 건드리지 않는다 — 즉 이 줄은
     * 트랜잭션에 위험을 더하지 않는다. 실제 처리 중 터지는 예외는
     * [com.lwg.challenge.service.notification.NotificationDispatcher] 가 삼킨다.
     *
     * 롤백되면 커밋이 없으므로 리스너가 아예 실행되지 않는다 — **롤백 시 미발송이 공짜로 성립한다.**
     */
    private fun publishNotification(
        recipientId: Long,
        actorId: Long,
        type: NotificationType,
        challengeId: Long,
        group: GroupNotice?,
    ) {
        eventPublisher.publishEvent(
            ChallengeNotificationEvent(
                recipientId = recipientId,
                actorId = actorId,
                type = type,
                challengeId = challengeId,
                group = group,
            ),
        )
    }

    private fun pendingVerification(challengeId: Long, userId: Long, createdAt: LocalDateTime) =
        Verification(
            id = null,
            challengeId = challengeId,
            userId = userId,
            status = VerificationStatus.PENDING,
            photoUrl = null,
            verifiedAt = null,
            createdAt = createdAt,
        )

    /**
     * 현재 KST 벽시계 시각. `clock` 빈이 KST 이므로 그대로 DB 저장 축과 일치한다 (ADR-0010).
     *
     * 예전에는 `clock.instant().atZone(UTC)` 로 UTC 벽시계를 만들었는데, 그게 레포의 나머지
     * 코드(엔티티 기본값 = JVM 기본 KST)와 9시간 어긋난 원인이었다.
     */
    private fun nowKst(): LocalDateTime = LocalDateTime.now(clock)

    /** 3명 이상 — 규칙 문장·그룹 알림 문구의 기준. 생성 시 인원이다(참가자 행은 지워지지 않는다). */
    private fun Challenge.isGroup(): Boolean = participants.size >= 3

    private fun Challenge.requiredId(): Long = id ?: error("저장된 challenge 의 id 가 null 일 수 없습니다")

    companion object {
        /** 미션 / 내기 최대 길이 (trim 후). api-contract 확정값. */
        const val MAX_TEXT_LENGTH = 100

        /** 초대 최대 인원 — 본인 포함 5명 (G7). */
        const val MAX_INVITEES = 4

        // ── 사용자 노출 문구 (api-contract 확정. 변경 시 계약 + 슬라이스 테스트 동시 수정) ──
        const val MSG_SELF_CHALLENGE = "자기 자신에게는 챌린지를 걸 수 없어요"
        const val MSG_MISSION_LENGTH = "미션은 1자 이상 100자 이하로 입력해주세요"
        const val MSG_BET_LENGTH = "내기 내용은 1자 이상 100자 이하로 입력해주세요"
        const val MSG_OPPONENT_NOT_FOUND = "상대를 찾을 수 없어요"
        const val MSG_NOT_FRIEND = "친구에게만 챌린지를 걸 수 있어요"
        const val MSG_DATE_OUT_OF_RANGE = "오늘부터 3개월 안의 날짜를 골라주세요"
        const val MSG_NOT_FOUND = "챌린지를 찾을 수 없어요"
        const val MSG_ALREADY_HANDLED = "이미 처리된 챌린지예요"
        const val MSG_EXPIRED = "마감이 지난 챌린지예요"
        const val MSG_NOT_MY_RECEIVED = "내가 받은 도전장이 아니에요"
        const val MSG_NOT_MY_SENT = "내가 보낸 도전장이 아니에요"
        const val MSG_ALREADY_OATHED = "이미 맹세를 마친 챌린지예요"
        const val MSG_CONTRACT_MISSING = "계약서를 찾을 수 없어요"

        // ── group-challenge 계약 §1·§5 신규 ──
        const val MSG_OPPONENTS_EMPTY = "함께할 친구를 골라주세요"
        const val MSG_TOO_MANY_OPPONENTS = "최대 4명까지 함께할 수 있어요"
        const val MSG_DUPLICATE_OPPONENT = "같은 친구를 두 번 고를 수 없어요"
        const val MSG_NOT_MINE = "내 챌린지가 아니에요"
        const val MSG_NOT_CHALLENGER = "신청자만 시작할 수 있어요"
        const val MSG_CANNOT_START_NOW = "지금 시작할 수 없는 챌린지예요"

        // ── point-bet 계약 §2·§4 신규 ──
        const val MSG_BET_TYPE_INVALID = "내기 종류를 선택해주세요"
        const val MSG_BET_MISMATCH = "내기 내용을 다시 확인해주세요"
        const val MSG_BET_POINT_INVALID = "걸 포인트를 1 이상 입력해주세요"
        /** 생성(700)·수락(705) 공통 문구 (계약 §1). */
        const val MSG_POINT_INSUFFICIENT = "포인트가 부족해요"
        private const val UNKNOWN_NICKNAME = "(알 수 없음)"

        // ── notification-landing 계약 §2 신규 ──
        /** 초대자 잔액 부족(생성 700) 문구의 꼬리. 앞에 이름이 붙는다 — [inviteePointShortMessage]. */
        const val MSG_INVITEE_POINT_SHORT_SUFFIX = "님의 포인트가 부족해서 걸 수 없어요"

        /**
         * `지연님의 포인트가 부족해서 걸 수 없어요` / `지연·소영님의 …` — 이름 사이는 붙여 쓴 가운뎃점, 초대 순(계약 §2).
         */
        fun inviteePointShortMessage(nicknames: List<String>): String =
            nicknames.joinToString("·") + MSG_INVITEE_POINT_SHORT_SUFFIX

        // ── point-ledger 계약 §7 신규 (L14) ──
        /** 초대자끼리 친구 아님(생성 700) 문구의 꼬리. 앞에 `지연·소영` 이 붙는다 — [nonFriendPairMessage]. */
        const val MSG_NON_FRIEND_PAIR_SUFFIX = "님은 서로 친구가 아니어서 포인트 내기를 함께할 수 없어요"

        /** `지연·소영님은 서로 친구가 아니어서 포인트 내기를 함께할 수 없어요` — 초대 순 첫 쌍 하나만(계약 §7). */
        fun nonFriendPairMessage(first: String, second: String): String = "$first·$second$MSG_NON_FRIEND_PAIR_SUFFIX"
    }
}

/** 걸 수 있는지 판정 결과 (notification-landing N7 §1). 잔액 숫자는 없다. */
data class BetEligibilityView(
    /** 판정에 쓴 금액 — 요청 그대로. */
    val betPoint: Long,
    /** 요청 순서 그대로, 같은 개수. */
    val items: List<BetEligibilityItemView>,
    /** point-ledger L14 — 요청 userIds 안에서 서로 친구가 아닌 쌍, 초대 순(first 가 먼저 초대된 쪽). 없으면 빈 목록. */
    val nonFriendPairs: List<Pair<Long, Long>> = emptyList(),
)

/** 초대자 한 명의 판정. `canBet` = 현재 잔액 ≥ betPoint. */
data class BetEligibilityItemView(
    val userId: Long,
    val canBet: Boolean,
)

/** 사람 한 명의 표시 정보. 탈퇴자는 익명화 닉네임 그대로, row 가 없으면 `(알 수 없음)`. */
data class PersonView(
    val userId: Long,
    val nickname: String,
    val profileImageUrl: String?,
)

/** 다른 참가자 한 명과 그 응답 (계약 §8·§9). */
data class MemberView(
    val person: PersonView,
    val isChallenger: Boolean,
    val response: ParticipantResponse,
)

/** 받은 도전장 1건 (계약 §9). */
data class ReceivedChallengeView(
    val challengeId: Long,
    val challenger: PersonView,
    val challengerMission: String,
    /** 내기 (point-bet 계약 §0.2). 컨트롤러가 3필드로 펼친다. */
    val bet: Bet,
    val challengeDate: LocalDate,
    val deadline: LocalDateTime,
    val createdAt: LocalDateTime,
    /** 나 포함, 거절자 제외. */
    val participantCount: Int,
    /** 신청자·나·거절자를 뺀 다른 초대자. 1:1 = 빈 목록. */
    val members: List<MemberView>,
)

/** 시작 대기 1건 (계약 §8). */
data class WaitingChallengeView(
    val challengeId: Long,
    val sentByMe: Boolean,
    val canStartNow: Boolean,
    val myMission: String,
    /** 내기 (point-bet 계약 §0.2). 컨트롤러가 3필드로 펼친다. */
    val bet: Bet,
    val deadline: LocalDateTime,
    /** 나를 뺀 전원(거절자 포함), 신청자 → 초대 순. */
    val members: List<MemberView>,
)
