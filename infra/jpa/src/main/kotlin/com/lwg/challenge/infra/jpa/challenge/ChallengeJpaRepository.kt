package com.lwg.challenge.infra.jpa.challenge

import com.lwg.challenge.infra.entity.challenge.ChallengeEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * challenges 테이블 CRUD. 모듈 외부에 노출되지 않음 (`ChallengeRepositoryImpl` 만 사용).
 *
 * 전부 JPQL 이다. (받은 도전장 목록은 ①까지 신청자 닉네임을 users JOIN 하는 native 였다 — 그룹에서 다른 초대자까지
 * 그려야 해 사람 정보를 서비스가 참가자 id 로 한 번에 조회하게 되면서 JPQL 로 바뀌었다.)
 * (`ChallengeEntity` 는 users 와 association 매핑이 없다. 도메인 순수성 유지를 위해 FK 를 Long 으로만 들고 있다.)
 *
 * ## "내 챌린지" 술어는 참가자 서브쿼리다 (V15, group-challenge-schema)
 *
 * 옛 `(challenger_id = :u OR opponent_id = :u)` 자리가 전부
 * `c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :u ...)` 로 바뀌었다.
 * 역할을 묻는 곳(받은 도전장 = OPPONENT, 탈퇴 = CHALLENGER)만 `p.role` 조건이 붙는다.
 *
 * 🔴 그룹(②)부터는 참가자 행이 있다고 당사자가 아니다 — 거절·제외된 사람의 행이 진행 중·종료 챌린지에 남는다.
 * 그래서 진행 중·종료를 묻는 술어는 **`p.signedAt IS NOT NULL`**(서명한 당사자)이다. 1:1 의 진행 중·종료는
 * 두 사람 다 서명했으므로 ①과 같은 결과다.
 * 여기서 돌려주는 [ChallengeEntity] 에는 참가자가 없다 — 도메인 조립은 `ChallengeRepositoryImpl` 이 한다.
 */
interface ChallengeJpaRepository : JpaRepository<ChallengeEntity, Long> {

    /**
     * 잠금 단건 조회 — **상태 전이 전용** (challenge-forfeit T-B3 기권 → group-challenge 수락·거절·지금 시작·취소).
     *
     * ⚠️ 실제로 나가는 SQL 은 `... where ce1_0.id=? for no key update` 다 —
     * Hibernate 6 PostgreSQL 방언의 `PESSIMISTIC_WRITE` 렌더링이다(실구동 로그 실측).
     *
     * 🔴 `findById` 를 오버라이드하지 않고 **다른 이름의 메서드**로 둔 것이 의도다.
     * 오버라이드하면 이 레포의 **모든 조회가 행을 잠그게 되어** 조회끼리 서로를 막는다.
     * 잠금이 필요한 곳만 이 이름을 부른다.
     *
     * 왜 잠가야 하는지는 `ChallengeRepository.findByIdForUpdate` KDoc 참조 —
     * 양쪽 당사자가 동시에 기권을 눌렀을 때 전적이 두 번 세어지는 경로를 막는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ChallengeEntity c WHERE c.id = :id")
    fun findByIdForUpdate(@Param("id") id: Long): ChallengeEntity?

    /**
     * 현재 사용자가 **서명했고 기권하지 않은** 당사자이면서 status 가 주어진 집합에 속한 챌린지를
     * deadline 오름차순으로 반환. "기권하지 않은" 근거는 `ChallengeRepository.findActiveByUser` KDoc.
     *
     * IN 절은 빈 컬렉션이면 Hibernate 가 빈 결과를 보장하지 않을 수 있어 호출부에서 가드.
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p
                         WHERE p.userId = :userId AND p.signedAt IS NOT NULL AND p.forfeited = FALSE)
           AND c.status IN (:statuses)
         ORDER BY c.deadline ASC
        """,
    )
    fun findActiveByUser(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): List<ChallengeEntity>

    /**
     * 최근 판정된 챌린지 — `status = 'COMPLETED' AND completed_at > :since`, `completed_at DESC`.
     *
     * 홈 목록의 결과 카드 (계약 §2.3). [findActiveByUser] 와 **합치지 않은** 이유는
     * `ChallengeRepository.findRecentlyCompletedByUser` KDoc 참조 — 정렬 키가 다르다.
     *
     * `status` 를 파라미터가 아니라 리터럴로 박은 것은 의도다. 이 쿼리는 `COMPLETED` 만
     * 의미가 있다 — `completed_at` 이 채워지는 상태가 그것뿐이라 다른 값을 넣으면
     * **조건이 조용히 빈 결과가 된다.** 넣을 수 없게 만드는 편이 낫다.
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :userId AND p.signedAt IS NOT NULL)
           AND c.status = 'COMPLETED'
           AND c.completedAt > :since
         ORDER BY c.completedAt DESC
        """,
    )
    fun findRecentlyCompletedByUser(
        @Param("userId") userId: Long,
        @Param("since") since: LocalDateTime,
    ): List<ChallengeEntity>

    /**
     * 계약서 보관함 — **한 달치** `status = 'COMPLETED'` 를 **귀속 날짜 DESC, id DESC** 로 반환
     * (mypage T-B1, 2026-08-28 월 단위 개정 → 2026-11-16 귀속 날짜 개정).
     *
     * ## 🔴 귀속 날짜 = `LEAST(challenge_date, completed_at 의 날짜)` — 범위와 정렬이 **같은 식**이다
     *
     * 범위만 바꾸고 정렬을 `challenge_date` 로 두면 월 표시와 목록 순서가 다른 축을 따른다
     * (기권 카드가 그 달 목록 맨 위에 마감일 순으로 끼어든다). 두 자리에 같은 식을 쓰고,
     * `ChallengeHistoryQueryIntegrationTest` 가 두 축을 갈라놓는 시드로 둘 다 고정한다.
     *
     * - **정상 판정**: `completed_at` 은 항상 마감(= `challenge_date + 1일 00:00`) 이후라
     *   LEAST = `challenge_date`. 2026-11-16 이전 규칙과 같다. 7월 31일 챌린지가 8월 1일 00:05 에
     *   판정돼도 **7월**에 남는다 — 아래 `completed_at` 단독을 기각한 이유가 그대로 보존된다.
     *   서버가 꺼져 판정이 며칠 밀려도 같다.
     * - **기권**: 마감 전에 `COMPLETED` 가 되므로 `completed_at < challenge_date` 이고 LEAST =
     *   **기권한 날**. 마감을 3개월 뒤까지 고를 수 있게 된 뒤(challenge-deadline-date), 기권한
     *   기록이 `challenge_date` 의 달 — **아직 오지 않은 달이라 열 수 없다** — 에 갇혀 최대
     *   3개월 동안 어디에도 안 보이던 문제를 이걸로 막는다(2026-11-16 사용자 결정).
     *
     * ## 🔴 `completed_at` 단독이 아니다
     *
     * [findRecentlyCompletedByUser] 와 **의도적으로 다르다.** 판정이 자정 직후 배치라
     * 7월 31일 챌린지의 `completed_at` 은 8월 1일 00:05 다. `completed_at` 으로 범위를 자르면
     * **7월 마지막 날 챌린지가 8월 응답에 들어간다** — 카드에 적힌 날짜(7/31)와 화면 상단의
     * 월 표시(8월)가 한 화면에서 다른 말을 하게 된다. (pm 이 처음 *"completedAt 월"* 로 안내했다가
     * 이 반례로 정정한 이력이 있다 — 되돌리지 마라.) 홈 목록이 `completed_at DESC` 인 것은
     * *"판정이 방금 났다"* 를 보여주는 다른 목적이라 서로 옳다.
     *
     * ## 🔴 범위가 반개구간이다 — `>= :monthStart AND < :nextMonthStart`
     *
     * `BETWEEN` 이나 `<= 말일` 을 쓰지 않는다. 말일을 계산하려면 2월·윤년을 다루는 분기가
     * 하나 생기는데, 반개구간은 **"다음 달 1일"** 하나만 알면 되고 그건
     * `YearMonth.plusMonths(1).atDay(1)` 로 분기 없이 나온다. 경계 버그가 생길 자리를 없앤다.
     *
     * 2차 키가 `id DESC` 인 이유: 귀속 날짜는 날짜라 같은 날 여러 건이 가능하다.
     * 동률에서 순서가 흔들리면 같은 목록을 두 번 불러올 때 카드 순서가 바뀐다.
     *
     * ## 인덱스 — 식이 인덱스를 잃게 하지 않는다 (2026-11-17 EXPLAIN 실측, V15 이후)
     *
     * 접근 경로는 `idx_challenge_participants_user`(내 참가자 행) → `challenges_pkey` 이고, status 와
     * 날짜 범위는 **그 뒤의 Filter** 다(`challenge_date` 인덱스는 없다). V15 이전에는
     * `(challenger_id, status)` / `(opponent_id, status)` 두 인덱스의 BitmapOr 였는데 그 컬럼들이
     * 사라지며 함께 갔다. 한 사용자의 참가 건수가 곧 스캔 범위라 식 인덱스는 두지 않았다.
     * (시드가 작으면 플래너가 Seq Scan 을 고른다 — `enable_seqscan=off` 로 위 경로를 확인했다.)
     *
     * `status` 를 리터럴로 박은 것은 [findRecentlyCompletedByUser] 와 같은 판단이다 —
     * 보관함은 `COMPLETED` 만 의미가 있고, 파라미터로 열어 두면 다른 값이 들어와
     * **조용히 빈 결과가 된다.** (`EXPIRED` 를 제외하는 근거는
     * `ChallengeRepository.findCompletedHistoryByUserInMonth` KDoc.)
     *
     * @param monthStart 조회 월의 1일 (포함)
     * @param nextMonthStart 다음 달 1일 (**미포함**)
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :userId AND p.signedAt IS NOT NULL)
           AND c.status = 'COMPLETED'
           AND LEAST(c.challengeDate, CAST(c.completedAt AS LocalDate)) >= :monthStart
           AND LEAST(c.challengeDate, CAST(c.completedAt AS LocalDate)) < :nextMonthStart
         ORDER BY LEAST(c.challengeDate, CAST(c.completedAt AS LocalDate)) DESC, c.id DESC
        """,
    )
    fun findCompletedHistoryByUserInMonth(
        @Param("userId") userId: Long,
        @Param("monthStart") monthStart: LocalDate,
        @Param("nextMonthStart") nextMonthStart: LocalDate,
    ): List<ChallengeEntity>

    /**
     * 이 사용자의 가장 이른 **보관함 귀속 날짜** — [findCompletedHistoryByUserInMonth] 와 **같은 식**의 MIN.
     * `COMPLETED` 가 없으면 null.
     *
     * 용도는 `firstArchivedMonth`(빈 상태 2종 판별)다 — `ChallengeRepository.findEarliestArchivedDate` KDoc.
     * 보관함 월과 다른 식을 쓰면 *"첫 기록은 X월"* 이라고 말해 놓고 X월을 열면 비어 있게 된다.
     *
     * 범위 조건이 없다 — 조회 중인 달과 무관한 사용자 단위 상수다.
     */
    @Query(
        """
        SELECT MIN(LEAST(c.challengeDate, CAST(c.completedAt AS LocalDate)))
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p WHERE p.userId = :userId AND p.signedAt IS NOT NULL)
           AND c.status = 'COMPLETED'
        """,
    )
    fun findEarliestArchivedDate(@Param("userId") userId: Long): LocalDate?

    /**
     * 배치 판정 대상 — `status IN (:statuses) AND deadline <= :now`, deadline 오름차순.
     *
     * 사용자 조건이 없는 유일한 쿼리다 (배치는 전 사용자를 본다). `<=` 경계와 "실행 시각이 아니라
     * deadline 기준" 의 근거는 `ChallengeRepository.findDueByStatus` KDoc 참조.
     *
     * `idx_challenges_deadline_status` 가 받는다. IN 절 빈 컬렉션 가드는 `findActiveByUser` 와
     * 같은 이유로 호출부에 있다.
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.status IN (:statuses)
           AND c.deadline <= :now
         ORDER BY c.deadline ASC
        """,
    )
    fun findDueByStatus(
        @Param("statuses") statuses: Collection<String>,
        @Param("now") now: LocalDateTime,
    ): List<ChallengeEntity>

    /**
     * 받은 도전장 목록 — `내가 아직 응답하지 않은 OPPONENT 참가자 AND status = 'PENDING' AND deadline > :now`.
     *
     * 🔴 "아직 응답하지 않은" = `signedAt IS NULL AND rejected = FALSE` (group-challenge). 1:1 에서는 PENDING 이면
     * 상대가 항상 미응답이라 이 두 조건이 없어도 같았다. 그룹에서는 서명한 초대자가 PENDING 에 남는다 —
     * 빠뜨리면 이미 서명한 도전장이 받은 도전장에 다시 뜬다.
     *
     * `deadline > :now` 가 lazy expiry 필터 — DB 의 status 는 PENDING 인 채로 두고 응답에서만 제외한다.
     * 마감 정각(`deadline = now`)은 아직 유효하므로 `>=` 가 아니라 `>` 를 쓴다
     * (`KstDeadlineCalculator.isExpired` 의 경계 규칙과 일치).
     *
     * ## 🔴 이 WHERE 절은 [findPendingReceivedIdsIn] 과 **같아야 한다**
     *
     * 저쪽은 같은 도메인 규칙(*"이 사용자가 아직 응답을 기다리는 신청"*)의 **두 번째 구현**이다 —
     * 여기는 홈 '받은 도전장' 목록으로, 저기는 알림의 `referencePending` 건별 불리언으로 답할 뿐
     * 묻는 질문이 같다. **이 세 조건 중 하나라도 고칠 일이 생기면 저쪽도 같이 고쳐라.**
     *
     * 어긋나면 나는 증상: *"알림은 탭되는데 홈 '받은 도전장'엔 그 카드가 없다"* 또는 그 반대.
     * 🔴 **조용히 틀린다** — 두 쿼리 다 성공하고 응답도 200 이라 예외도 로그도 남지 않는다.
     *
     * ⚠️ 특히 **`deadline > :now` 를 빼지 마라.** 위의 lazy expiry 때문에 마감이 지난 row 도
     * `status = 'PENDING'` 인 채로 정상적으로 존재한다 — 조건을 빼면 **만료된 신청이 "대기 중"으로
     * 나간다.** 그건 `referencePending` 이 애초에 고치려던 버그의 재발이다.
     *
     * **하나로 합치지 않은 이유**: SELECT 절(엔티티 / id)·정렬·`id IN` 절이 다르다. 대신
     * **`ChallengeReceivedPredicateBindingTest` 가 두 쿼리 문자열을 묶어 놓는다** — 한쪽에서
     * 조건이 빠지면 그 테스트가 깨진다.
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p
                         WHERE p.userId = :me AND p.role = 'OPPONENT'
                           AND p.signedAt IS NULL AND p.rejected = FALSE)
           AND c.status = 'PENDING'
           AND c.deadline > :now
         ORDER BY c.createdAt DESC
        """,
    )
    fun findReceivedPending(
        @Param("me") me: Long,
        @Param("now") now: LocalDateTime,
    ): List<ChallengeEntity>

    /**
     * 시작 대기 — 내가 **서명한** `PENDING` ∧ 마감 전, `id DESC` (group-challenge 계약 §8).
     *
     * [findReceivedPending] 의 짝이다 — 같은 lazy expiry(`deadline > :now`), 반대 응답(서명함 / 아직 안 함).
     * 신청자는 생성 시 서명하므로 1:1 보낸 도전장도 여기 걸린다(G20).
     * 정렬이 `created_at` 이 아니라 `id` 인 것은 ADR-0014 의 *"순서는 id"* 를 새 목록에 적용한 것이다.
     */
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p
                         WHERE p.userId = :userId AND p.signedAt IS NOT NULL)
           AND c.status = 'PENDING'
           AND c.deadline > :now
         ORDER BY c.id DESC
        """,
    )
    fun findWaitingByUser(
        @Param("userId") userId: Long,
        @Param("now") now: LocalDateTime,
    ): List<ChallengeEntity>

    /**
     * [findReceivedPending] 의 **건별 판정판** — 주어진 id 중 이 사용자가 응답 대기 중인 것의 id 만.
     *
     * `:opponentId 가 아직 응답하지 않은 OPPONENT 참가자 AND id IN :ids AND status = 'PENDING' AND deadline > :now`.
     * 알림 목록이 `referencePending` 을 채울 때 페이지당 **1회** 부른다.
     *
     * ## 🔴 WHERE 절 3개가 [findReceivedPending] 과 **같아야 한다 — 그게 요구사항이다**
     *
     * 이건 같은 도메인 규칙(*"이 사용자가 아직 응답을 기다리는 신청"*)의 **두 번째 구현**이다.
     * 홈의 '받은 도전장'과 알림의 *"아직 응답 대기인가"* 는 **같은 질문**이라, 조건이 갈라지는 순간
     * 두 화면이 서로 다른 답을 낸다. 한쪽 WHERE 를 고칠 일이 생기면 다른 쪽도 같이 고쳐라.
     *
     * 어긋나면 나는 증상: *"알림은 탭되는데 홈 '받은 도전장'엔 그 카드가 없다"* 또는 그 반대.
     * 🔴 **조용히 틀린다** — 두 쿼리 다 성공하고 응답도 200 이라 예외도 로그도 남지 않는다.
     *
     * **하나로 합치지 않은 이유**: SELECT 절·정렬이 다르다(저쪽은 엔티티 목록, 이쪽은 id 만). 대신
     * **`ChallengeReceivedPredicateBindingTest` 가 두 쿼리 문자열을 묶어 놓는다** — 한쪽에서
     * 조건이 빠지면 그 테스트가 깨진다.
     *
     * ## 🔴 `deadline > :now` 가 빠지면 조용히 틀린다
     *
     * 마감이 지나도 DB 의 status 는 `PENDING` 그대로다 (lazy expiry — [findReceivedPending]).
     * 즉 **`status = 'PENDING'` 만으로는 만료된 신청까지 «대기 중» 으로 집는다.** 쿼리는 성공하고
     * 행도 나오므로 로그에 아무것도 안 남는다. 경계가 `>=` 가 아니라 `>` 인 것도 저쪽과 같다
     * (마감 정각은 아직 유효 — `KstDeadlineCalculator.isExpired`).
     *
     * `status` 를 리터럴로 박은 것은 [findRecentlyCompletedByUser] 와 같은 판단이다 — 이 조회는
     * `PENDING` 만 의미가 있고, 파라미터로 열어 두면 다른 값이 흘러들어 **조용히 빈 결과**가 된다.
     *
     * 필요한 것은 **id 뿐**이라 엔티티를 물어 올 이유가 없다 (`SELECT c.id`).
     *
     * IN 절 빈 컬렉션 가드는 [findActiveByUser]·[findDueByStatus] 와 같은 이유로 호출부에 있다.
     */
    @Query(
        """
        SELECT c.id
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p
                         WHERE p.userId = :opponentId AND p.role = 'OPPONENT'
                           AND p.signedAt IS NULL AND p.rejected = FALSE)
           AND c.id IN (:ids)
           AND c.status = 'PENDING'
           AND c.deadline > :now
        """,
    )
    fun findPendingReceivedIdsIn(
        @Param("opponentId") opponentId: Long,
        @Param("ids") ids: Collection<Long>,
        @Param("now") now: LocalDateTime,
    ): List<Long>

    /**
     * 탈퇴자가 **보낸** `PENDING` 챌린지의 id (mypage T-B4 — 회원탈퇴). 삭제는 [deleteAllByIdIn].
     *
     * OPPONENT 로 받은 것은 **대상이 아니다** — 수락할 사람이 사라져 자연 만료되므로
     * 지울 이유가 없고, 지우면 상대가 보낸 도전장을 잃는다. 전체 근거는
     * `ChallengeRepository.deletePendingSentBy` KDoc.
     *
     * ## 🔴 왜 벌크 DELETE 한 방이 아니라 id 를 먼저 뽑는가 (group-challenge-schema)
     *
     * 챌린지 행에는 계약서와 참가자 행이 FK(ON DELETE 없음)로 붙어 있어 **그것들을 먼저** 지워야 한다.
     * 그런데 "보낸 것" 은 참가자 행(role = CHALLENGER)으로만 알 수 있으므로, 참가자를 지운 뒤에는
     * 같은 술어로 챌린지를 다시 찾을 수 없다. 그래서 id 를 한 번 뽑아 세 DELETE 가 같은 집합을 쓴다.
     *
     * ## 🔴 `status` 를 파라미터로 열지 않은 이유가 여기서는 특히 무겁다
     *
     * [findRecentlyCompletedByUser] 는 잘못된 값이 들어오면 **조용히 빈 결과**가 되는 정도지만,
     * 이건 DELETE 의 대상 선정이다 — 파라미터로 받으면 `IN_PROGRESS`/`COMPLETED` 가 흘러들어 **보존해야 할
     * 챌린지를 지우는 쿼리**가 된다. 계약서·서명·사진·결과가 딸린, 상대의 기록이기도 한
     * row 들이다. 넣을 수 없게 리터럴로 박는다.
     */
    @Query(
        """
        SELECT c.id
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p
                         WHERE p.userId = :userId AND p.role = 'CHALLENGER')
           AND c.status = 'PENDING'
        """,
    )
    fun findPendingIdsSentBy(@Param("userId") userId: Long): List<Long>

    /**
     * [findPendingIdsSentBy] 의 **잠금 엔티티판** (point-bet, 회원탈퇴 환불). id 오름차순 + `PESSIMISTIC_WRITE`.
     *
     * 탈퇴 트랜잭션의 첫 문장으로 불러 보낸 `PENDING` 을 잠그고, 서명자 전원을 환불한 뒤 [findPendingIdsSentBy] 로
     * 같은 집합을 지운다. 🔴 **WHERE 절이 [findPendingIdsSentBy] 와 같아야 한다** — 갈리면 환불한 집합과 지운 집합이
     * 달라져 포인트가 지워진 챌린지에 묶이거나 이중 환불된다. 한쪽을 고치면 다른 쪽도 고쳐라.
     *
     * id 오름차순은 잠금 순서(챌린지 행 → 사용자 행) 를 모든 다인 경로에서 같게 두기 위해서다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT c
          FROM ChallengeEntity c
         WHERE c.id IN (SELECT p.challengeId FROM ChallengeParticipantEntity p
                         WHERE p.userId = :userId AND p.role = 'CHALLENGER')
           AND c.status = 'PENDING'
         ORDER BY c.id ASC
        """,
    )
    fun findPendingSentByForUpdate(@Param("userId") userId: Long): List<ChallengeEntity>

    /**
     * ⚠️ 벌크 DELETE 라 영속 컨텍스트를 거치지 않는다 (`FriendshipJpaRepository.deleteAllByUserId`
     * 와 같은 주의). 탈퇴 경로는 삭제 후 challenges 를 다시 읽지 않는다.
     */
    @Modifying
    @Query("DELETE FROM ChallengeEntity c WHERE c.id IN (:ids)")
    fun deleteAllByIdIn(@Param("ids") ids: Collection<Long>): Int
}
