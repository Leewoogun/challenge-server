package com.lwg.challenge.domain.point

import java.time.LocalDateTime

/**
 * 포인트 잔액·원장 영속성 추상 (point-bet). 구현체는 `:infra:repositoryimpl` 의 `PointRepositoryImpl`.
 *
 * ## 🔴 `users.points` 를 읽고 쓰는 유일한 경로다
 *
 * 잔액은 `User`/`UserEntity` 에 매핑하지 않는다 — 로그인의 사용자 MERGE 가 다른 트랜잭션의 차감·지급을 옛 값으로
 * 덮는 lost update 를 막기 위해서다(계획서 D1). 잔액 변경은 [change] 한 메서드(조건부 UPDATE + 원장 1행)뿐이라
 * `points = Σ 원장 amount` 가 구조로 성립한다.
 */
interface PointRepository {

    /**
     * 잔액 변경 + 원장 1행. **호출부 트랜잭션 안에서만** 부른다.
     *
     * 구현: `UPDATE users SET points = points + :amount WHERE id = :userId AND points + :amount >= 0`
     * - 영향 행 1 → `point_ledger` 1행 INSERT → `true`
     * - 영향 행 0 → 아무것도 쓰지 않고 `false` (잔액 부족 또는 사용자 없음)
     *
     * 검사와 차감이 한 문장이다 — `SELECT ... FOR UPDATE` 를 따로 두지 않는다(계약 §9). 사용자 행 잠금은 이 UPDATE 가
     * 암묵적으로 건다(잠금 순서: 챌린지 행 → 사용자 행 user_id 오름차순).
     *
     * 원장 UNIQUE(`challenge_id, user_id, reason`) 및 지급 부분 유니크(`user_id, reason WHERE challenge_id IS NULL`)
     * 위반은 인프라 예외가 그대로 올라가 트랜잭션을 롤백시킨다 — 이중 처리의 최후 안전망이며 정상 흐름에서는 도달하지 않는다.
     *
     * @param challengeId 지급 사유([PointReason.isGrant])면 null, 그 외 필수
     * @param amount [PointReason.BET_LOCK] 은 음수, 그 외 양수 ([PointLedgerEntry] 불변식)
     * @param at 원장 `created_at` (KST)
     * @return 반영됐으면 true, 잔액 부족·사용자 없음이면 false
     */
    fun change(userId: Long, challengeId: Long?, reason: PointReason, amount: Long, at: LocalDateTime): Boolean

    /** 현재 잔액. 사용자 행이 없으면 null. (`/users/me`) */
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
}
