package com.lwg.challenge.domain.friendrecord

import com.lwg.challenge.domain.challenge.Challenge
import java.time.LocalDateTime

/**
 * **특정 친구와의** 챌린지 읽기 포트 — 친구 전적 화면 전용 (friend-record T-B1·T-B2).
 *
 * 세 조회 모두 두 사람 사이를 **양방향**으로 본다 — 내가 건 것과 친구가 건 것이 모두 잡힌다.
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
     * 두 사람 사이 `COMPLETED` 를 `(신청자, 신청자 outcome)` 으로 GROUP BY 한 건수 — 역할 기준 `result` 는
     * 신청자 outcome 에서 되돌린다(V15). 기권 건 포함(기권도 `COMPLETED` + 결과). 0건이면 빈 목록.
     */
    fun countCompletedResults(me: Long, friendId: Long): List<CompletedResultCount>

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
