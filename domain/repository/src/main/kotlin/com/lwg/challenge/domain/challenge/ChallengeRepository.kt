package com.lwg.challenge.domain.challenge

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 챌린지 영속성 추상.
 *
 * 구현체는 `:infra:repositoryimpl` 의 `ChallengeRepositoryImpl`.
 */
interface ChallengeRepository {

    /**
     * [userId] 가 **서명한 당사자이고 기권하지 않은** 챌린지 중 상태가 [statuses] 에 속한 것을 `deadline` 오름차순으로.
     *
     * home-feed 응답에서 사용. IN_PROGRESS 만 넘기면 진행 중 챌린지 목록이 된다.
     *
     * 🔴 **기권하지 않은** 이 조건인 이유 — 진행 중 목록은 *"내가 지금 인증할 수 있는 것"* 이다(design §5.3).
     * 1:1 기권은 즉시 `COMPLETED` 라 이 조건에 닿지 않고, 그룹에서 남은 사람이 2명 이상일 때 기권한 사람만
     * 걸러진다(group-challenge 계약 §10, pm 확인 Q1). 거절·제외된 참가자 행도 서명이 없어 빠진다.
     */
    fun findActiveByUser(userId: Long, statuses: Collection<ChallengeStatus>): List<Challenge>

    /**
     * 최근 판정된 챌린지 — `내가 서명한 당사자 AND status = COMPLETED AND completed_at > :since`, `completed_at DESC`.
     *
     * 홈 목록(`/challenges/active`)이 진행 중 카드 **뒤에** 이어 붙이는 결과 카드다 (계약 §2.3).
     *
     * ## 🔴 [findActiveByUser] 를 확장하지 않고 메서드를 나눈 이유
     *
     * 두 목록은 **정렬 기준이 다르다** — 진행 중은 `deadline ASC`(급한 순, 행동 대상)이고
     * 결과는 `completed_at DESC`(최신 순, 확인 대상)다. 한 쿼리로 합치면 상태에 따라 정렬 키가
     * 바뀌는 `CASE` 정렬이 되고, **그게 정확히 나중에 읽을 수 없게 되는 종류의 SQL 이다.**
     * 조회가 1회 늘지만 두 쿼리 다 인덱스를 탄다 — 목록 하나 그리는 데 쿼리 하나 더 쓰는 값으로
     * 읽히는 SQL 을 산다.
     *
     * ## 🔴 `EXPIRED` 는 여기 걸리지 않는다
     *
     * 조건이 `status = COMPLETED` 라 만료(= 계약 미체결)는 애초에 대상이 아니다. 승부가 성립한
     * 적이 없으므로 결과 카드로 보여줄 것도 없다 (계약 §2.3 / §3.1).
     *
     * @param since 이 시각 **이후**에 판정된 것만. 호출부가 `now - N일` 로 계산해 넘긴다 —
     *   "며칠" 을 아는 것은 프로퍼티를 주입받는 서비스이지 저장소가 아니다.
     */
    fun findRecentlyCompletedByUser(userId: Long, since: LocalDateTime): List<Challenge>

    /**
     * 계약서 보관함 — `내가 서명한 당사자 AND status = COMPLETED` 중
     * **귀속 날짜가 `[monthStart, nextMonthStart)` 에 드는 것**을 `귀속 날짜 DESC, id DESC` 로 반환
     * (mypage T-B1, 2026-08-28 월 단위 개정 → 2026-11-16 귀속 날짜 개정).
     *
     * **귀속 날짜 = `LEAST(challenge_date, completed_at 의 날짜)`.** 정상 판정이면 `challenge_date`
     * 그대로이고, **기권은 기권한 날**이다 — 마감 전에 끝난 기록이 아직 오지 않은 마감 월에 갇혀
     * 보이지 않던 문제(마감 최대 3개월, challenge-deadline-date)를 막는다. 상세는 구현체 KDoc.
     *
     * ## 🔴 [findRecentlyCompletedByUser] 와 축이 다르다 — 그게 이 메서드가 따로 있는 이유다
     *
     * 그쪽은 `completed_at` 이고 이쪽은 **귀속 날짜**(정상 판정에선 `challenge_date`)다. 판정이 자정 직후 배치라
     * 7월 31일 챌린지의 `completed_at` 은 8월 1일 00:05 다 — `completed_at` 으로 범위를 자르면
     * **7월 마지막 날 챌린지가 8월 응답에 들어가서**, 카드에 적힌 날짜(7/31)와 화면 상단의 월
     * 표시(8월)가 한 화면에서 서로 다른 말을 한다. 반대로 홈 목록은 *"판정이 방금 났다"* 를
     * 보여주는 것이 목적이라 `completed_at` 이 맞다. **같은 row 라도 화면의 목적이 다르면
     * 조회 축이 다르다.**
     *
     * ## 🔴 `EXPIRED` 는 대상이 아니다
     *
     * 만료는 **성립조차 못 한 신청**이라 계약서·서명·사진·결과가 전부 없다 — 보관함에 올리면
     * 증거가 0인 카드가 된다. 조건이 `status = COMPLETED` 라 애초에 걸리지 않는다.
     *
     * ## 페이지네이션 — **필요가 사라졌다** (2026-08-28 월 단위 개정)
     *
     * 1차(전체 반환)에서는 이 목록이 *"프로젝트 최초의 무한히 자라는 목록"* 이라 페이지네이션
     * 도입 1순위였다. 월 단위가 되면서 **한 응답의 상한이 한 달치로 고정**됐다. 다른 엔드포인트의
     * 페이지네이션 논의는 그대로 남지만 **보관함은 그 목록에서 빠진다.**
     *
     * ⚠️ 2026-11-17 중복 제한 제거(결정 G12, group-challenge-schema) 이후 *"같은 상대와는 하루 한 판"*
     * 이라는 상한 근거는 **사라졌다** — 같은 친구·같은 마감일로 여러 판이 가능하다. 한 달치 카드 수는
     * 이제 사용자 행동에만 묶인다. 월 단위가 여전히 실사용 규모를 담는다고 보고 그대로 두되, 규모 신호가
     * 오면 이 판단을 다시 연다.
     *
     * @param monthStart 조회 월의 1일 (포함)
     * @param nextMonthStart 다음 달 1일 (**미포함**). 반개구간인 이유는 구현체 KDoc 참조
     */
    fun findCompletedHistoryByUserInMonth(
        userId: Long,
        monthStart: LocalDate,
        nextMonthStart: LocalDate,
    ): List<Challenge>

    /**
     * 이 사용자의 가장 이른 **보관함 귀속 날짜** — [findCompletedHistoryByUserInMonth] 와 같은 식
     * `LEAST(challenge_date, completed_at 의 날짜)` 의 MIN. 종료 기록이 없으면 null.
     * (2026-11-16 `findEarliestCompletedChallengeDate` 에서 개명 — 값이 더는 `challengeDate` 가 아니다.)
     *
     * ## 🔴 보관함의 **과거 하한**이다 — 앱의 `<` 비활성 판정에 쓴다
     *
     * 하한의 목적은 *"확정적으로 빈 달의 사막으로 걸어 들어가지 않게 한다"* 이다. 이 날짜의
     * 월보다 이전은 **0건인 것이 보장**된다. 하한을 두지 않으면 화살표가 영원히 살아 있어
     * 사용자가 *"더 뒤에 있나"* 를 확인할 방법이 없고, 보관함은 *"이게 네 기록 전부다"* 라고
     * 주장하는 화면이라 **화면이 그 주장을 못 하게 된다.**
     *
     * ## ⚠️ 이 값은 **오늘을 넘지 않고, 과거로는 드물게 밀린다** (2026-11-16 귀속 날짜 개정 이후)
     *
     * 귀속 날짜 ≤ `completed_at` 의 날짜 ≤ 오늘이라 **미래가 될 수 없다**(개정 전에는 먼 날짜
     * 챌린지를 기권하면 `challenge_date` 의 미래 날짜가 최소값이 될 수 있었다).
     *
     * 내려가는 경우는 하나다: 기권이 최소값 F 를 만든 뒤, 마감은 지났지만 판정 배치 전이던
     * 챌린지(`challenge_date` < F)가 늦게 `COMPLETED` 가 될 때. 평소엔 자정 직후 배치까지의 몇 분이고,
     * 서버가 꺼져 판정이 밀리면 그만큼 넓어진다. *"내려가지 않는다"* 로 단정하지 마라.
     * 보관함은 2026-08-28 개정으로 이 값을 하한으로 쓰지 않는다(`ChallengeHistoryPage.firstArchivedMonth`).
     *
     * 0건이면 null 이고, 그때 호출부는 하한을 **이번 달**로 삼는다(= 상한과 같아져 양쪽 화살표가
     * 모두 죽는다). 아무 데도 기록이 없는데 뒤로 걷게 두면 *"더 찾아보면 있을지도"* 라는 거짓
     * 기대를 만든다.
     */
    fun findEarliestArchivedDate(userId: Long): LocalDate?

    /** id 로 단건 조회. 없으면 null. (수락/거절/취소의 권한·상태 검증 진입점) */
    fun findById(id: Long): Challenge?

    /**
     * id 로 단건 조회 + **행 잠금** (`PESSIMISTIC_WRITE`). 없으면 null. **상태를 바꾸는 쓰기 전용**
     * (기권 · 그룹 이후 수락·거절·지금 시작·취소).
     *
     * ⚠️ **로그에서 찾을 때는 `for no key update` 로 검색해라.** Hibernate 6 의 PostgreSQL
     * 방언이 `PESSIMISTIC_WRITE` 를 그렇게 렌더한다(2026-09-05 실구동 로그 실측) —
     * `for update` 로 grep 하면 **0건이 나오고, 잠금이 안 걸린 줄로 오해하게 된다.**
     * 두 잠금 모드는 서로 충돌하므로 동시 기권을 직렬화하는 목적에는 차이가 없다.
     *
     * ## 🔴 왜 잠그는가 — 여러 사람이 같은 row 를 동시에 노린다
     *
     * 1:1 에서는 기권만 양쪽이 부를 수 있었다(수락·거절은 opponent, 취소는 challenger 혼자). **그룹에서는
     * 수락·거절도 여러 사람이 동시에 부른다** — 잠그지 않으면 두 사람이 동시에 마지막 응답을 보낼 때 둘 다
     * *"아직 대기자가 있다"* 를 읽어 **아무도 시작시키지 않거나**, 지금 시작과 마지막 수락이 겹쳐 시작이 두 번
     * 일어난다(group-challenge). 판정 배치는 단일 스레드다.
     *
     * 잠금 없이 두면 이렇게 깨진다 — READ COMMITTED 에서 두 트랜잭션이 **둘 다** `IN_PROGRESS`
     * 를 읽고 통과한 뒤, 나중 것이 앞 것의 기권자와 결과를 **덮어쓰고 전적을
     * 한 번 더 올린다.** `total_challenges` 는 소급 정정이 불가능하다.
     *
     * `FOR UPDATE` 로 잠그면 두 번째 트랜잭션은 첫 번째 커밋을 기다렸다가 **갱신된 row 를 다시
     * 읽는다**(Postgres EvalPlanQual). 그때 status 가 `COMPLETED` 라 **기존 `IN_PROGRESS`
     * 게이트가 그대로 두 번째를 막는다** — 동시성을 위한 별도 규칙이 없다는 것이 핵심이다.
     *
     * ⚠️ **읽기 경로에서 부르지 마라.** 조회에 쓰면 사용자 요청이 서로를 막기 시작한다.
     * 상태를 전이시키는 트랜잭션의 **첫 문장**으로만 쓴다 (그래야 잠금 순서가 하나로 고정된다).
     *
     * 배치 판정·만료(`findDueByStatus` → `judge`/`expire`)도 point-bet 부터 이 잠금을 탄다 — 돈이 걸리면서
     * 배치와 기권·취소의 경합이 이중 지급·이중 환불 경로가 되기 때문이다 (`ChallengeJudgementService` KDoc).
     */
    fun findByIdForUpdate(id: Long): Challenge?

    /**
     * 받은 도전장 목록 — 내가 **아직 응답하지 않은(`WAITING`) 초대받은 사람**인 `PENDING` 챌린지 중
     * **마감이 지나지 않은 것**. `created_at DESC`.
     *
     * 그룹에서 서명하면 이 목록에서 빠지고 [findWaitingByUser] 로 간다(group-challenge 계약 §9).
     * 사람 정보는 호출부가 참가자 id 로 한 번에 조회한다.
     *
     * 마감 지난 row 는 DB 에서 `PENDING` 인 채로 남고 **응답에서만 제외**된다 (lazy expiry —
     * `EXPIRED` 로 전이시킬 배치가 아직 없다. challenge-create spec 리스크 항목).
     *
     * @param opponentId 조회자(= 도전장을 받은 사람) id
     * @param now 마감 비교 기준 시각. **KST LocalDateTime** — `challenges.deadline` 과 같은 축이어야 한다 (ADR-0010).
     */
    fun findReceivedPending(opponentId: Long, now: LocalDateTime): List<Challenge>

    /**
     * 시작 대기 목록 (G19·G20) — 내가 **서명한**(신청자 포함) `PENDING` 챌린지 중 마감이 지나지 않은 것. `id DESC`.
     *
     * 1:1 보낸 도전장도 여기 든다(G20). [findReceivedPending] 과 합치면 *"내가 응답할 것"* 과
     * *"남을 기다리는 것"* 이 한 목록이 된다 — 홈이 두 섹션으로 가르는 이유가 그것이라 나눴다.
     * 같은 lazy expiry(`deadline > :now`)를 쓴다.
     *
     * 페이지네이션이 없다 — 대상이 마감 전 `PENDING`(마감 최대 3개월)뿐이라 상한이 있다(계약 §8).
     */
    fun findWaitingByUser(userId: Long, now: LocalDateTime): List<Challenge>

    /**
     * [ids] 중 [opponentId] 가 **아직 응답을 기다리고 있는** 챌린지의 id 집합.
     *
     * `:opponentId 가 WAITING 인 OPPONENT 참가자 AND id IN :ids AND status = PENDING AND deadline > :now`.
     * 알림 목록의 `referencePending` 산출에 쓴다 — 한 페이지의 `CHALLENGE_REQUEST` 참조 id 를
     * 모아 **한 번에** 묻는다 (`NotificationQueryService` KDoc).
     *
     * ## 🔴 조건 3개가 [findReceivedPending] 과 **같아야 한다**
     *
     * 두 조회는 *"이 사람이 지금 응답할 수 있는 신청"* 이라는 **같은 술어**를 서로 다른 화면에서
     * 묻는다 — 홈은 목록으로, 알림은 건별 불리언으로. 조건이 갈라지면 그 즉시 두 화면이 서로 다른
     * 말을 한다: 알림에서는 눌리는데 홈에는 그 카드가 없거나, 반대로 홈에는 있는데 알림이 죽어 있다.
     * **한쪽을 고칠 때 반드시 다른 쪽도 본다.**
     *
     * ## 🔴 `deadline > :now` 를 빼면 만료된 신청이 «대기 중» 으로 나간다
     *
     * 마감이 지난 row 는 DB 에서 **`PENDING` 인 채로 남는다** — `EXPIRED` 로 전이시키는 것은
     * 배치이고, 그 전까지 응답에서만 빠진다 (lazy expiry — [findReceivedPending] KDoc).
     * 그래서 `status = PENDING` 만으로는 **정상적으로 존재하는 만료 row 를 전부 `true` 로
     * 내려보낸다.** 앱은 탭을 허용하고, 사용자는 **홈의 받은 도전장이 비어 있는 화면**에 도착한다
     * — 이 필드가 애초에 막으려던 바로 그 증상이다.
     *
     * ## 삭제된 챌린지는 분기 없이 `false` 가 된다
     *
     * 챌린저가 `PENDING` 을 취소하면 row 가 **물리 삭제**된다 ([deleteById]). 지워진 id 는 결과
     * 집합에 들어올 수 없으므로 호출부의 `id in 집합` 판정이 그대로 `false` 다 —
     * *"삭제됐는가"* 를 따로 묻는 조회가 필요 없다.
     *
     * @param ids 조회할 챌린지 id. **빈 컬렉션이면 호출 자체를 하지 마라** —
     *   `IN` 절 빈 컬렉션 가드는 [findActiveByUser]·[findDueByStatus] 와 같이 호출부 책임이다.
     * @param now 마감 비교 기준 시각. **KST LocalDateTime** — `challenges.deadline` 과 같은 축이어야 한다 (ADR-0010).
     * @return [ids] 의 **부분집합**. 하나도 안 걸리면 빈 집합이다.
     */
    fun findPendingReceivedIdsIn(opponentId: Long, ids: Collection<Long>, now: LocalDateTime): Set<Long>

    /**
     * `status IN (:statuses) AND deadline <= :now` — **배치 판정 대상 선정** (challenge-result T-B1).
     *
     * `deadline` 오름차순. 사용자 축이 전혀 없는 유일한 조회다 — 배치는 전 사용자의 챌린지를 본다.
     *
     * ## 🔴 기준이 **실행 시각이 아니라 `deadline`** 이라는 게 소급 판정의 전부다
     *
     * "지난 자정에 마감된 것" 을 찾는 게 아니라 "마감이 이미 지난 것" 을 전부 찾는다. 그래서
     * 서버가 자정에 죽어 있었든 사흘을 죽어 있었든, **다음 실행 한 번이 밀린 분을 전부 집는다.**
     * 스케줄러는 "언제 볼까" 만 정하고 소급성은 이 쿼리가 보장한다 — 재시도 큐도, 마지막 실행
     * 시각을 기록하는 테이블도 필요 없는 이유다.
     *
     * ## 🔴 경계는 `<=` 다 — 마감 정각을 **포함**한다
     *
     * [findReceivedPending] 의 `deadline > :now` 와 정확히 상보적이다. 정각이 되는 순간 그쪽
     * 목록에서 사라지고 이쪽 판정 대상이 된다 — 두 조건 사이에 **어느 쪽에도 속하지 않는 틈이
     * 없다.** (accept 경로의 `KstDeadlineCalculator.isExpired` 는 `<` 로 사용자에게 유리한 쪽을
     * 택하는데, 배치는 00:05 에 도므로 정각 동시성이 실제로 발생하지 않는다.)
     *
     * `idx_challenges_deadline_status` 가 이 조회를 받는다 (V1__init.sql).
     *
     * @param statuses 대상 상태. `IN_PROGRESS` 면 판정 대상, `PENDING` 이면 만료 대상이다 —
     *   둘은 처리가 완전히 달라서(전적 집계 유무) 호출부가 따로 부른다.
     * @param now 마감 비교 기준 시각. **KST LocalDateTime** — `challenges.deadline` 과 같은 축이어야 한다 (ADR-0010).
     */
    fun findDueByStatus(statuses: Collection<ChallengeStatus>, now: LocalDateTime): List<Challenge>

    /**
     * 저장 (id == null 이면 INSERT, 있으면 MERGE). 참가자 행(미션·서명·거절·결과·기권)까지 함께 쓴다 —
     * 참가자를 쓰는 저장소는 이것 하나다(서명이 계약서 저장소에서 옮겨 왔다, group-challenge).
     * 참가자는 추가만 된다 — 생성 이후 참가자 구성은 바뀌지 않는다.
     */
    fun save(challenge: Challenge): Challenge

    /**
     * 저장 후 즉시 flush.
     *
     * 신규 생성(INSERT) 분기에서 사용. `save` 만 호출하면 flush 가 트랜잭션 commit 시점으로 미뤄져
     * 제약 위반이 service 의 try/catch 밖에서 터진다 (friends 2차에서 실제로 겪은 문제 —
     * 의도한 code 700 대신 500 으로 노출됐다).
     */
    fun saveAndFlush(challenge: Challenge): Challenge

    /**
     * row 물리 삭제 — 챌린저의 PENDING 취소에서만 사용. `CANCELED` 상태를 도입하지 않기 위한 선택.
     * 참가자 행도 함께 지운다(V15). 계약서는 호출부가 **먼저** 지운다(`ChallengeCommandService.cancel`).
     */
    fun deleteById(id: Long)

    /**
     * [userId] 가 **challenger 인 `PENDING`** 챌린지 전부 + **행 잠금**(`PESSIMISTIC_WRITE`), id 오름차순. **회원탈퇴 전용** (point-bet O1).
     *
     * [deletePendingSentBy] 로 지우기 **전에** 서명자 전원에게 판돈을 환불하려고 읽는다(계약 §5 탈퇴 경로).
     * 탈퇴 트랜잭션의 **첫 문장**으로만 부른다 — 잠금 순서(챌린지 행 → 사용자 행)를 고정하기 위해서다.
     *
     * 🔴 술어가 [deletePendingSentBy] 와 **같아야 한다**(`status = PENDING ∧ challenger = userId`) — 갈리면
     * 환불한 집합과 지운 집합이 달라진다. 호출부는 두 결과의 건수를 대조한다.
     */
    fun findPendingSentByForUpdate(userId: Long): List<Challenge>

    /**
     * [userId] 가 **challenger 인 `PENDING`** 챌린지를 전부 물리 삭제(그룹이면 서명한 다른 사람이 있어도 통째로). **회원탈퇴 전용** (mypage T-B4).
     *
     * ## 🔴 왜 보낸 것만 지우고 받은 것은 두는가 — 정책의 절반이 반대 방향이다
     *
     * **보낸 것(challenger)**: 남겨 두면 상대가 그 도전장을 **수락할 수 있다.** 그런데 탈퇴자는
     * 로그인이 불가해 인증을 올릴 수 없으므로, 수락되는 순간 **결과가 이미 정해진 챌린지**가
     * 새로 시작된다. 그건 승부가 아니다.
     *
     * **받은 것(opponent)**: 수락 권한이 탈퇴자에게 있는데 그가 없으므로 **아무도 수락할 수
     * 없다.** 마감이 지나면 자연 만료되므로 지울 이유가 없다 — 지우면 상대(살아 있는 사용자)가
     * *"내가 보낸 도전장"* 을 잃는다.
     *
     * ## 왜 물리 삭제가 안전한가
     *
     * `PENDING` 에는 사진·결과가 없고, 계약서는 **신청자 혼자 서명한 미완성본**뿐이다. 챌린저가
     * 직접 취소할 때도 그 계약서를 지운다(`ChallengeCommandService.cancel`) — 탈퇴는 그 경로를
     * 일괄로 밟는 것뿐이다.
     *
     * ## 🔴 계약서 → 참가자 → 챌린지 순으로 **함께** 지운다 (group-challenge-schema, 의도된 예외 2)
     *
     * 이 KDoc 은 원래 *"PENDING 에는 계약서·서명이 하나도 없다"* 고 적었다. soul-oath 가 신청 시점에
     * 계약서를 만들면서 그 전제가 거짓이 됐고, 이 메서드는 챌린지 행만 지우다가
     * `contracts_challenge_id_fkey` 위반으로 **보낸 PENDING 이 있는 사용자의 탈퇴 전체를 실패**시켰다
     * (2026-11-17 throwaway DB 재현). 지금은 세 테이블을 FK 순서대로 지운다.
     *
     * ⚠️ `IN_PROGRESS`·`COMPLETED` 는 **절대 대상이 아니다.** 조건이 `status = 'PENDING'`
     * 리터럴로 고정돼 있어 다른 상태가 흘러들 수 없다 (`ChallengeJpaRepository` 의 같은 판단).
     *
     * 🔴 술어가 [findPendingSentByForUpdate] 와 같아야 한다 (point-bet — 탈퇴 환불 집합 = 삭제 집합).
     *
     * @return 삭제된 row 수. 0 건도 정상이다. 탈퇴 경로는 [findPendingSentByForUpdate] 건수와 대조한다.
     */
    fun deletePendingSentBy(userId: Long): Int
}
