package com.lwg.challenge.infra.entity.point

import com.lwg.challenge.domain.point.PointLedgerEntry
import com.lwg.challenge.domain.point.PointReason
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime

/**
 * `point_ledger` 테이블 JPA 매핑 (V17 point-bet, V19 point-ledger — `counterparty_user_id`).
 *
 * **append-only** — 갱신 경로가 없으므로 `@PreUpdate` 를 두지 않는다. `created_at` 은 호출부가 넘긴 KST 시각이다.
 * `challenge_id` 는 FK 없이 Long 으로만 든다 — 챌린지 행이 물리 삭제돼도 원장은 남는다(계약 §9).
 *
 * `counterparty_user_id` 도 Long 으로만 든다(연관 매핑 없음) — FK users 는 DB 가 지킨다(탈퇴는 익명화라 행이 남는다).
 *
 * 사유·부호·challengeId·상대방 불변식은 DB CHECK 와 도메인 [PointLedgerEntry] init 이 같은 규칙으로 지킨다.
 */
@Entity
@Table(name = "point_ledger")
class PointLedgerEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long? = null,

    @Column(name = "user_id", nullable = false, updatable = false)
    var userId: Long,

    /** 지급 사유(SIGNUP_GRANT/MIGRATION_GRANT)면 null. */
    @Column(name = "challenge_id", updatable = false)
    var challengeId: Long? = null,

    /** `PointReason` enum name. */
    @Column(name = "reason", nullable = false, length = 20, updatable = false)
    var reason: String,

    /** BET_LOCK 음수 · BET_TRANSFER/SETTLE/FORFEIT ±(0 금지) · 그 외 양수. */
    @Column(name = "amount", nullable = false, updatable = false)
    var amount: Long,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: LocalDateTime,

    /** 친구 장부의 상대방(V19). BET_TRANSFER·SETTLE·FORFEIT 에만 non-null. */
    @Column(name = "counterparty_user_id", updatable = false)
    var counterpartyUserId: Long? = null,
) {
    /** 모르는 `reason` 은 CHECK 가 막으므로 던진다. */
    fun toDomain(): PointLedgerEntry = PointLedgerEntry(
        id = id,
        userId = userId,
        challengeId = challengeId,
        reason = PointReason.valueOf(reason),
        amount = amount,
        createdAt = createdAt,
        counterpartyUserId = counterpartyUserId,
    )

    companion object {
        fun fromDomain(e: PointLedgerEntry): PointLedgerEntity = PointLedgerEntity(
            id = e.id,
            userId = e.userId,
            challengeId = e.challengeId,
            reason = e.reason.name,
            amount = e.amount,
            createdAt = e.createdAt,
            counterpartyUserId = e.counterpartyUserId,
        )
    }
}
