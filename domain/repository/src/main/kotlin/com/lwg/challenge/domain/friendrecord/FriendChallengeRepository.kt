package com.lwg.challenge.domain.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
import java.time.LocalDateTime

/**
 * **특정 친구와의** 챌린지 읽기 포트 — 친구 전적 화면 전용 (friend-record T-B1·T-B2).
 *
 * 세 조회 모두 두 사람 사이를 **양방향**으로 보고, 🔴 **두 사람이 다 `SIGNED`** 인 판만 센다
 * (group-challenge 계약 §12) — 그룹에서 한쪽이 거절·제외됐으면 그 판은 두 사람의 판이 아니다.
 * 진행 중의 `PENDING` 만 예외로 *"둘 다 `REJECTED` 가 아님"* 이다(아직 응답 전인 사람이 있을 수 있다).
 *
 * ## 🔴 왜 [com.lwg.challenge.domain.challenge.ChallengeRepository] 에 얹지 않았나
 *
 * 1. **#4 그룹 챌린지 대비.** 그룹이 들어오면 *"이 친구와의 챌린지"* 의 정의(1:1 행 → 참가자 테이블
 *    조인)가 바뀐다. 그 변경이 이 포트의 구현 하나에 갇히게 한다.
 * 2. `ChallengeRepository` 는 서비스 테스트의 손으로 쓴 fake 가 7곳에서 구현한다. 메서드를 늘리면
 *    친구 전적과 무관한 테스트 7개가 같이 흔들린다.
 *
 * ## 🔴 스코어와 목록이 **같은 테이블·같은 술어**다 — `friend_records` 를 읽지 않는다
 *
 * 불변식 `myWins + friendWins + draws + bothLose == 목록 전체 건수` 를 구조로 세우기 위해서다.
 * `friend_records` 를 읽지 않는 근거(losses 가 LOSE·BOTH_LOSE 를 합쳐 센다 / 2026-08-25 이전분 부재)는
 * friend-record api-contract §1 *"스코어 출처"*.
 *
 * 구현체는 `:infra:repositoryimpl` 의 `FriendChallengeRepositoryImpl`.
 */
interface FriendChallengeRepository {

    /**
     * 두 사람 사이 `COMPLETED` **전부** — 스코어 집계용, 순서 무관.
     *
     * ①까지는 `(신청자, outcome)` GROUP BY 건수였다. 그룹(G6)에서는 스코어가 **쌍 결과**라 저장된 참가자
     * `outcome` 으로 셀 수 없고(그룹 승자 둘은 쌍으로는 무승부) 판마다 쌍의 인증 여부로 다시 판정해야 해서,
     * 집계를 SQL 에서 [PairOutcome] 으로 옮겼다. 한 쌍의 종료 판 수는 두 사람의 활동량에 묶인다.
     */
    fun findAllCompleted(me: Long, friendId: Long): List<Challenge>

    /**
     * 진행 중 — `(PENDING AND deadline > :now) OR IN_PROGRESS`, `deadline ASC, id ASC`.
     *
     * `PENDING` 의 `deadline > :now` 는 받은 도전장 목록(`ChallengeRepository.findReceivedPending`)과
     * 같은 lazy expiry 필터다 — 마감이 지난 `PENDING` 은 DB 에 그대로 남아 있다.
     * `IN_PROGRESS` 는 마감이 지났어도 판정 배치 전까지 싣는다(홈 진행 중 목록과 같다).
     *
     * @param now **KST LocalDateTime** — `challenges.deadline` 과 같은 축 (ADR-0010).
     */
    fun findOngoing(me: Long, friendId: Long, now: LocalDateTime): List<Challenge>

    /**
     * 지난 챌린지 한 페이지 — `COMPLETED` 만, **`id DESC`** (ADR-0014). `challenge_date` 축이 아니다.
     *
     * @param nextChallengeId null 이면 첫 페이지. 값이 있으면 **포함 경계** `id <= :nextChallengeId`.
     * @param limit 가져올 최대 행 수. 호출부가 `size + 1` 을 넘겨 초과분으로 다음 페이지 유무를 안다.
     */
    fun findCompletedPage(me: Long, friendId: Long, nextChallengeId: Long?, limit: Int): List<Challenge>
}
