package com.lwg.challenge.service.challenge

import com.lwg.challenge.domain.challenge.ChallengeRepository
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.ChallengeVerdict
import com.lwg.challenge.domain.userrecord.UserRecord
import com.lwg.challenge.domain.userrecord.UserRecordRepository
import com.lwg.challenge.domain.userrecord.applying
import com.lwg.challenge.domain.verification.VerificationRepository
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.service.point.PointService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime

/**
 * 챌린지 **1건** 판정 — 트랜잭션 경계가 여기다 (challenge-result T-B2·T-B3, 계약 §3.1·§3.3·§3.4).
 *
 * ## 🔴 왜 [ChallengeJudgementRunner] 와 빈을 나눴나 — self-invocation
 *
 * 대상 선정 루프와 건별 판정을 **같은 빈**에 두면, 루프가 `this.judge(id)` 를 부르는 순간
 * Spring AOP 프록시를 타지 않아 **`@Transactional` 이 아무 효과가 없다.** 어노테이션은 그대로
 * 붙어 있고, 컴파일도 되고, 테스트도 초록이다 — 운영에서만 한 챌린지의 상태 변경과 전적 갱신이
 * 서로 다른 (사실상 없는) 트랜잭션에서 일어나 부분 커밋이 남는다.
 *
 * 자기 호출을 프록시로 되돌리는 방법(`AopContext.currentProxy()`, 자기 자신 지연 주입)도 있지만
 * 전부 "잊으면 조용히 깨지는" 쪽이다. **빈을 나누는 것이 유일하게 확실한 방법**이라 나눴다.
 * 이 클래스에 대상 선정 로직을 다시 끌어오지 마라.
 *
 * ## 🔴 멱등 — 진입 시 상태를 **다시 확인**한다
 *
 * Runner 가 목록을 뽑은 시점과 이 메서드가 도는 시점 사이에 상태가 바뀔 수 있다 (재기동 직후
 * cron 과 startup 실행이 겹치는 경우, 앞 건이 오래 걸린 경우). 그때 두 번 판정하면
 * **전적이 두 번 세어진다** — `total_challenges` 는 되돌릴 방법이 없다. 그래서 `IN_PROGRESS`
 * 가 아니면 아무것도 하지 않고 `false` 를 돌려준다.
 *
 * ## 🔴 알림을 보내지 않는다 — 이건 구조로 보장된다
 *
 * 계약 §3.2 가 *"발송하지 않는다. notifications row 증가 0"* 이라고 못박았다.
 * **생성자에 `ApplicationEventPublisher` 가 없는 것 자체가 그 보장이다** — 넣는 순간 이 문단이
 * 거짓이 되므로, 결과 알림이 범위에 들어오는 날 이 KDoc 부터 고쳐라.
 *
 * ⚠️ **기권(challenge-forfeit)은 이 문단을 깨지 않았다.** `CHALLENGE_FORFEITED` 를 발행하는
 * 것은 [ChallengeForfeitService] 이고 이 빈은 여전히 publisher 를 모른다. 그래서 **자정 배치가
 * 판정한 건은 기권 건이든 아니든 알림 0건**이라는 사실이 그대로다.
 *
 * ## 🔴 기권도 **이 함수를 탄다** (challenge-forfeit T-B3)
 *
 * 기권은 즉시 확정이지만 판정·`COMPLETED` 전이·전적 집계를 **새로 쓰지 않는다.**
 * [ChallengeForfeitService] 가 기권자(참가자 행의 `forfeited`, V15)만 기록하고, 남은 사람이 1명이면(G4) 이 메서드를
 * 그대로 부른다. 남은 사람이 2명 이상이면 챌린지가 계속되고, 마감에 자정 배치가 이 메서드로 판정한다(G16).
 * 그래서 기권 경로와 자정 배치 경로가 **같은 코드**이며, 갈릴 수가 없다.
 *
 * 🔴 **기권 전용 집계 함수를 만들지 마라.** 만드는 순간 `ChallengeVerdict` KDoc 이 경계하는
 * *"두 벌의 규칙"* 이 실제로 생긴다.
 *
 * ## 🔴 포인트 정산·만료 환불도 여기다 (point-bet 계약 §5·§6)
 *
 * `COMPLETED` 로 가는 유일한 함수라 정산 경로(자정 배치 · 1:1 기권 · 그룹에서 1명 남는 기권)가 자동으로 하나다.
 * 돈이 걸리면서 *"배치 vs 기권/취소"* 경합이 이중 지급·이중 환불 경로가 되므로 [judge]·[expire] 의 첫 조회를
 * **`findByIdForUpdate`** 로 잠근다(계획 D6). 기권은 같은 트랜잭션에서 이미 같은 행을 잠근 채 [judge] 를 부르므로
 * 재진입 잠금은 무해하다. 2차 안전망은 원장 부분 유니크(V19 — RELEASE 1회 · 쌍당 TRANSFER 1행).
 * 그래도 `ApplicationEventPublisher` 는 없다 — 위 "알림을 보내지 않는다" 는 그대로다.
 */
@Service
class ChallengeJudgementService(
    private val challengeRepository: ChallengeRepository,
    private val verificationRepository: VerificationRepository,
    private val userRecordRepository: UserRecordRepository,
    private val clock: Clock,
    /** 정산·만료 환불 (point-bet). `MANDATORY` — 이 빈의 트랜잭션 안에서만 부른다. */
    private val pointService: PointService,
) {

    /**
     * `IN_PROGRESS` 챌린지 1건을 판정하고 전적까지 **한 트랜잭션에서** 반영한다.
     *
     * 상태 전이·verification FAILED 전이·`user_stats` 가 전부 같은 트랜잭션이라
     * 하나라도 터지면 전부 되돌아간다 (계약 §3.3). 부분 반영된 전적은 소급 수정이 불가능하므로
     * 이 원자성이 이 메서드의 존재 이유에 가깝다.
     *
     * @return 실제로 판정했으면 true. 대상이 아니어서(없음/이미 처리됨) 건너뛰었으면 false.
     *   예외는 삼키지 않는다 — 실패는 Runner 가 세고 로그로 남긴다.
     */
    @Transactional
    fun judge(challengeId: Long): Boolean {
        // 🔴 잠금 조회 — 트랜잭션 첫 문장(계획 D6). 기다린 쪽은 갱신된 행을 다시 읽어 아래 가드에서 멈춘다.
        val challenge = challengeRepository.findByIdForUpdate(challengeId) ?: return false
        // 멱등 가드. 목록을 뽑은 뒤 상태가 바뀌었으면 여기서 끝난다.
        if (challenge.status != ChallengeStatus.IN_PROGRESS) return false

        val now = LocalDateTime.now(clock)
        val verifications = verificationRepository.findAllByChallengeIds(listOf(challengeId))
            .associateBy { it.userId }

        // 🔴 판정 대상은 **서명한 당사자**다 — 거절·제외된 사람은 계약 당사자가 아니고 인증 행도 없다.
        val contestants = challenge.signed
        // 🔴 row 부재 = 미인증. PENDING / FAILED 도 전부 미인증이다 (ChallengeVerdict KDoc).
        //    userId → 판정 입력 환산은 **호출부 책임**이다. 기권 여부를 판정에 넣는 곳도 여기 한 곳뿐이라
        //    기권 경로와 배치 경로가 같은 줄을 탄다.
        val outcomes = ChallengeVerdict.decideAll(
            contestants.map { p ->
                ChallengeVerdict.Standing(
                    verified = verifications[p.userId]?.status == VerificationStatus.VERIFIED,
                    forfeited = p.forfeited,
                )
            },
        )
        val outcomeByUser = contestants.map { it.userId }.zip(outcomes).toMap()

        // 계약 §3.1 "미인증 시 자동 패배" 이행. 🔴 row 가 없으면 **만들지 않는다** —
        // VerificationService 가 "수락 없이 인증된 챌린지를 만들지 않는다" 며 거부하는 것과 같은 이유로,
        // 배치가 없던 인증 row 를 창조하면 데이터가 깨진 사실이 감춰진다.
        // VERIFIED 인 쪽은 건드리지 않는다.
        contestants.forEach { p ->
            val verification = verifications[p.userId] ?: return@forEach
            if (verification.status == VerificationStatus.PENDING) {
                verificationRepository.save(verification.copy(status = VerificationStatus.FAILED))
            }
        }

        val completed = challenge.copy(
            status = ChallengeStatus.COMPLETED,
            completedAt = now,
            participants = challenge.participants.map { p -> outcomeByUser[p.userId]?.let { p.copy(outcome = it) } ?: p },
        )
        // 🔴 정산(point-ledger L4·L5, 계약 §6) — 판정값·기권 여부만 입력으로 받는다. TEXT 면 그대로 돌아온다.
        //    잠금 순서: 챌린지 행(위) → 사용자 행(userId 오름차순) → user_stats(아래).
        challengeRepository.save(pointService.settle(completed, now))

        // user_stats — 신규 사용자는 row 가 없을 수 있어 0 채움에서 시작한다 (계약 §3.3 "row 부재").
        // 🔴 참가자별 정확히 1건(G5). 진행 중 그룹에서 먼저 기권한 사람도 **여기서** 반영된다 — 기권 시점에는
        //    결과(LOSE)만 기록하고 전적은 챌린지가 끝날 때 한 번에 쓴다(group-challenge 계약 §7, pm 확인 Q4).
        //    그래서 전적을 쓰는 경로는 이 함수 하나이고, 이중 집계의 자리가 없다.
        outcomeByUser.forEach { (userId, outcome) ->
            userRecordRepository.save(recordOf(userId).applying(outcome, now))
        }

        // 🔴 friend_records 는 더 적재하지 않는다 — 테이블째 사라졌다(V15, 결정 G14). 읽는 곳이 0 이었고,
        //    친구 전적은 원천(참가자 행)에서 집계한다(FriendChallengeRepository).

        return true
    }

    /**
     * `PENDING` 인 채 마감을 넘긴 챌린지를 `EXPIRED` 로 정리한다 (계약 §3.1 후단).
     *
     * ## 🔴 이건 판정이 **아니다**
     *
     * 참가자 `outcome` 은 null 로 남고 `completedAt` 도 건드리지 않으며, **전적을
     * 갱신하지 않는다.** 상대가 수락한 적이 없어 계약서가 체결되지 않았고, 승부가 성립한 적이
     * 없기 때문이다. 여기서 `BOTH_LOSE` 로 집계해 버리면 *"도전장을 받고 무시당한 사람"* 의
     * 패배 수가 올라간다 — 본인은 아무것도 하지 않았는데.
     *
     * `status == COMPLETED ⟺ 서명자 outcome != null` 이라는 계약 §1 의 불변식(그룹 기권자만 예외로 먼저 채워진다)도 이 선택이 지킨다.
     *
     * 이 전이가 하는 일은 응답에서만 걸러지던 lazy expiry 를 **DB 상태까지 정리**하는 것뿐이다
     * (`findReceivedPending` 의 `deadline > :now` 필터가 이미 목록에서는 빼고 있었다).
     *
     * @return 실제로 만료시켰으면 true. `PENDING` 이 아니면(이미 EXPIRED / 수락됨) false.
     */
    @Transactional
    fun expire(challengeId: Long): Boolean {
        // 🔴 잠금 조회(계획 D6) — 만료와 신청 취소·마지막 수락이 겹쳐도 환불은 한 번이다.
        val challenge = challengeRepository.findByIdForUpdate(challengeId) ?: return false
        if (challenge.status != ChallengeStatus.PENDING) return false

        challengeRepository.save(challenge.copy(status = ChallengeStatus.EXPIRED))
        // 서명자 전원 환불(point-bet 계약 §5). 미서명자는 묶인 게 없다.
        pointService.refundSigned(listOf(challenge), LocalDateTime.now(clock))
        return true
    }

    private fun recordOf(userId: Long): UserRecord =
        userRecordRepository.findByUserId(userId) ?: UserRecord.empty(userId)
}
