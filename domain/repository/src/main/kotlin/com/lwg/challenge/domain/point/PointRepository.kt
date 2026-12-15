package com.lwg.challenge.domain.point

import java.time.LocalDateTime

/**
 * 포인트 잔액·원장 영속성 추상 (point-bet). 구현체는 `:infra:repositoryimpl` 의 `PointRepositoryImpl`.
 *
 * ## 🔴 `users.points` 를 읽고 쓰는 유일한 경로다
 *
 * 잔액은 `User`/`UserEntity` 에 매핑하지 않는다 — 로그인의 사용자 MERGE 가 다른 트랜잭션의 차감·지급을 옛 값으로
 * 덮는 lost update 를 막기 위해서다(계획서 D1). 잔액 변경은 아래 세 메서드(각각 UPDATE 한 문장 + 원장 1행)뿐이라
 * `points = Σ 원장 amount` 가 구조로 성립한다.
 *
 * ## 🔴 잔액 경계 (point-ledger L19) — 조건부 / 새 음수 금지 / 무조건 세 갈래
 *
 * 잔액은 음수가 될 수 있다(V19 가 DB CHECK 를 지웠다). 대신 **0 이상에서 음수로 내려가는 원장 행은 SETTLE 받는 쪽뿐**이고,
 * 그 경계를 이 포트의 메서드 분리가 지킨다(DB 는 UPDATE 문장에서 사유를 볼 수 없다):
 *
 * | 메서드 | UPDATE 조건 | 쓰는 곳 |
 * |---|---|---|
 * | [change] | 차감: `points + d ≥ 0` · 증가: 항상 | 그 외 전부(BET_LOCK·FORFEIT 차감, 모든 증가) |
 * | [debitTransferPayer] | `points < 0 OR points − x ≥ 0` (새로 음수가 되지 않는다) | 판 종료 정산 낸 사람 `BET_TRANSFER` |
 * | [debitSettleReceiver] | 없음(무조건) | "받았어요" 받는 사람 `SETTLE` — **여기 하나** |
 *
 * - [change] 는 [PointReason.hasDedicatedDebit] 사유(SETTLE·BET_TRANSFER)의 차감을 받지 않는다(`IllegalArgumentException`) —
 *   전용 메서드를 우회해 조건을 바꿔 끼울 수 없다. 전용 메서드는 사유를 인자로 받지 않는다(사유가 이름에 고정).
 * - 증가가 무조건인 이유: 음수인 사람(SETTLE 뒤)에게 환불·해제·받는 흐름·정산 +m 이 들어와도 결과가 여전히 음수일 수 있다 —
 *   그때 막으면 파기·판정·정산이 실패한다. 증가는 잔액을 내리지 않으므로 경계와 무관하다.
 * - [debitSettleReceiver] 호출부가 `LedgerService.confirm` 하나뿐임은 `NegativeBalanceBoundaryTest`(service 테스트, 소스 검사)가 고정한다.
 */
interface PointRepository {

    /**
     * **조건부** 잔액 변경 + 원장 1행. **호출부 트랜잭션 안에서만** 부른다.
     *
     * 구현: `UPDATE users SET points = points + :amount WHERE id = :userId AND (:amount > 0 OR points + :amount >= 0)`
     * - 차감은 결과가 0 이상일 때만 — `BET_LOCK`(잔액 ≥ 건 금액, L19 에서도 그대로)·`FORFEIT`. 잔액이 이미 음수면 어떤 차감도 실패한다.
     * - 증가는 항상(사용자 행만 있으면) — 클래스 KDoc "잔액 경계".
     * - 영향 행 1 → `point_ledger` 1행 INSERT → `true`
     * - 영향 행 0 → 아무것도 쓰지 않고 `false` (잔액 부족 또는 사용자 없음)
     *
     * 검사와 차감이 한 문장이다 — `SELECT ... FOR UPDATE` 를 따로 두지 않는다(계약 §9). 사용자 행 잠금은 이 UPDATE 가
     * 암묵적으로 건다(잠금 순서: 챌린지 행 → 사용자 행 user_id 오름차순).
     *
     * 원장 유니크(V19 부분 유니크 인덱스) 위반은 인프라 예외가 그대로 올라가 트랜잭션을 롤백시킨다 — 이중 처리의
     * 최후 안전망이며 정상 흐름에서는 도달하지 않는다:
     * - 상대방 없는 챌린지 사유 `(challenge_id, user_id, reason)` — LOCK·REFUND·RELEASE 각 1회
     * - `BET_TRANSFER` `(challenge_id, user_id, counterparty_user_id)` — 한 판 한 쌍 1행(사람마다)
     * - 지급 `(user_id)` — SIGNUP_GRANT·MIGRATION_GRANT 중 1회
     *
     * @param challengeId [PointReason.isChallengeBound] 면 필수, 아니면 null
     * @param amount 부호는 [PointLedgerEntry] 불변식(BET_LOCK 음수 · BET_TRANSFER/SETTLE/FORFEIT ±0 금지 · 그 외 양수)
     * @param at 원장 `created_at` (KST)
     * @param counterpartyUserId 친구 장부의 상대방 — [PointReason.hasCounterparty] 면 필수, 아니면 null
     * @return 반영됐으면 true, 잔액 부족·사용자 없음이면 false
     * @throws IllegalArgumentException [PointReason.hasDedicatedDebit] 사유(SETTLE·BET_TRANSFER)의 차감 — 전용 메서드로
     */
    fun change(
        userId: Long,
        challengeId: Long?,
        reason: PointReason,
        amount: Long,
        at: LocalDateTime,
        counterpartyUserId: Long? = null,
    ): Boolean

    /**
     * 판 종료 정산의 **낸 사람** `BET_TRANSFER`(−[amount], 상대방 = [receiverId]) + 원장 1행. **호출부 트랜잭션 안에서만**.
     *
     * 구현: `UPDATE users SET points = points - :amount WHERE id = :userId AND (points < 0 OR points - :amount >= 0)`
     * — 이 행이 잔액을 **0 이상에서 음수로 새로 내리지는 않는다**(DB 조건). 이미 음수인 사람(SETTLE 뒤, L19)은 통과한다 —
     * 진행 중이던 판에서 진 사람의 판정이 실패하지 않게. 그 사람의 판 종료 순변화가 0 이상(같은 트랜잭션의 `BET_RELEASE` +betPoint,
     * 낸 금액 합 = betPoint)이라는 근거는 호출부 `PointService.settle` 이 도메인에서 검사한다.
     *
     * @param amount 양수(낸 금액 x)
     * @return 반영됐으면 true, 조건 불만족·사용자 없음이면 false (정상 흐름에서는 도달하지 않는다 — settle 순서가 보장)
     */
    fun debitTransferPayer(userId: Long, challengeId: Long, receiverId: Long, amount: Long, at: LocalDateTime): Boolean

    /**
     * 🔴 **무조건** 차감 — "받았어요" 확정의 **받는 사람** `SETTLE`(−[amount], 상대방 = [payerId]) + 원장 1행 (L19).
     * **호출부 트랜잭션 안에서만**. 잔액이 0 이상에서 음수로 내려갈 수 있는 **유일한** 경로다.
     *
     * 구현: `UPDATE users SET points = points - :amount WHERE id = :userId` (잔액 조건 없음).
     * 실제 돈은 이미 오갔다 — 장부는 사실을 기록한다. 음수인 동안 새 포인트 판은 [change] 의 `BET_LOCK` 조건이 막는다.
     *
     * 호출부는 `LedgerService.confirm` 하나뿐이다(`NegativeBalanceBoundaryTest` 고정).
     *
     * @param amount 양수(확정 금액 m)
     * @return 반영됐으면 true, 사용자 행이 없으면 false
     */
    fun debitSettleReceiver(userId: Long, payerId: Long, amount: Long, at: LocalDateTime): Boolean

    /** 현재 잔액. 사용자 행이 없으면 null. (`/users/me`) — L19 로 음수일 수 있다. */
    fun balanceOf(userId: Long): Long?

    /**
     * 여러 사용자의 현재 잔액을 한 번에 읽는다(notification-landing N7 — 걸 수 있는지 판정). **잠그지 않는다**(일반 SELECT).
     * 사용자 행이 없는 id 는 결과에 없다. 빈 입력이면 빈 맵(쿼리 없음).
     *
     * 🔴 이 숫자는 서비스 안에서 판정(`잔액 ≥ betPoint`)에만 쓴다 — 응답으로 내리지 않는다(계약 §0).
     */
    fun balancesOf(userIds: Collection<Long>): Map<Long, Long>

    /** 사용자별 원장, id 오름차순. 불변식(`points = Σ amount`) 검증용. */
    fun findLedgerByUser(userId: Long): List<PointLedgerEntry>

    /** 챌린지별 원장, id 오름차순. 챌린지 행이 삭제돼도 남는다(FK 없음). 환불·정산 검증용. */
    fun findLedgerByChallenge(challengeId: Long): List<PointLedgerEntry>

    // ─── point-ledger (장부·정산·탈퇴) ────────────────────────────────

    /**
     * 사용자 행 잠금 — **`user_id` 오름차순**으로 하나씩 `SELECT ... FOR NO KEY UPDATE`. **호출부 트랜잭션 안에서만** 부른다.
     *
     * 정산 확정·보냈어요·탈퇴처럼 "장부를 읽고 → 그 값으로 쓰는" 경로가 판 결과 정산(조건부 UPDATE 가 같은 행을 같은 순서로
     * 잠근다)과 겹칠 때 한쪽을 뒤로 민다(계약 §4 동시성). 잠근 뒤의 조회는 READ COMMITTED 라 앞 트랜잭션이 커밋한 원장을 본다.
     *
     * 🔴 `FOR UPDATE` 가 아니라 `FOR NO KEY UPDATE` 인 이유: 챌린지 생성은 참가자 행 INSERT 로 사용자 행에 `FOR KEY SHARE`
     * (FK 검사)를 건 채 신청자 행을 UPDATE 한다. `FOR UPDATE` 는 `KEY SHARE` 와 충돌해, 같은 두 사람의 생성·확정이 엇갈리면
     * 교착이 생긴다. `FOR NO KEY UPDATE` 는 UPDATE 가 거는 잠금과 같은 세기라 판 결과 정산과는 직렬화되고 FK 검사와는 충돌하지 않는다.
     *
     * 없는 id 는 조용히 건너뛴다.
     */
    fun lockUsers(userIds: Collection<Long>)

    /**
     * [userId] 관점 친구별 장부(뷰 `friend_point_balances`, L15) — 상대 id → 금액(양수 받을 돈, 음수 줄 돈).
     * **0 인 쌍도 포함한다**(정산으로 0 이 된 쌍) — 0 을 빼는 것은 호출부 몫(계약 §1).
     */
    fun friendBalancesOf(userId: Long): Map<Long, Long>

    /** [userId] 관점 [friendId] 와의 장부(원장 상대방 행 합). 행이 없으면 0. */
    fun friendBalance(userId: Long, friendId: Long): Long

    /**
     * 친구별 장부 내역(계약 §2) — [userId] 의 원장 중 상대방이 [friendId] 인 행, **id 내림차순**, [limit] 건까지.
     *
     * @param nextLedgerEntryId 이 id **이하**(포함 경계)만. null 이면 첫 페이지. ADR-0014 — 직전 응답의 다음 페이지 첫 항목 id.
     * @param limit 호출부는 `size + 1` 을 넣는다(초과분 1건 = 다음 페이지 있음).
     */
    fun findFriendLedgerPage(userId: Long, friendId: Long, nextLedgerEntryId: Long?, limit: Int): List<PointLedgerEntry>

    /**
     * [userId] 의 챌린지별 `BET_TRANSFER` 합(계약 §7-1 `myNetTransfer`). [challengeIds] 중 흐름 행이 있는 것만 키가 있다
     * (없으면 호출부가 0 으로 본다). 빈 입력이면 빈 맵(쿼리 없음).
     */
    fun netTransfersOf(userId: Long, challengeIds: Collection<Long>): Map<Long, Long>

    /**
     * [userId] 의 판돈이 **아직 묶여 있는** 챌린지 id — `BET_LOCK` 이 있고 그 판의 `BET_REFUND`·`BET_RELEASE`·(레거시)`BET_PAYOUT`
     * 이 없는 것, id 내림차순. 서명한 PENDING·IN_PROGRESS 포인트 판의 원장 쪽 표현이다(point-bet I3) — 탈퇴 L13 검사의 후보.
     * 호출부는 챌린지 상태로 한 번 더 거른다.
     */
    fun findLockedChallengeIds(userId: Long): List<Long>
}
