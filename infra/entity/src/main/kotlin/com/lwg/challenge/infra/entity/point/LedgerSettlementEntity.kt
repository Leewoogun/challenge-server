package com.lwg.challenge.infra.entity.point

import com.lwg.challenge.domain.point.LedgerSettlement
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.LocalDateTime

/**
 * `point_settlements` 테이블 JPA 매핑 (V19 point-ledger — 계약 §3·§4). 장부의 원본이 아니다(원본은 원장 SETTLE 두 줄).
 *
 * 미확정 행은 "보냈어요" 덮어쓰기(금액·시각·방향)와 "받았어요" 확정(confirmed_at·금액)으로 갱신된다 — 그래서 원장과 달리 갱신 경로가 있다.
 * `payer_id`·`receiver_id` 는 Long 으로만 든다(연관 매핑 없음) — FK users 는 DB 가 지킨다.
 */
@Entity
@Table(name = "point_settlements")
class LedgerSettlementEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long? = null,

    @Column(name = "payer_id", nullable = false)
    var payerId: Long,

    @Column(name = "receiver_id", nullable = false)
    var receiverId: Long,

    @Column(name = "amount", nullable = false)
    var amount: Long,

    @Column(name = "sent_at")
    var sentAt: LocalDateTime? = null,

    @Column(name = "confirmed_at")
    var confirmedAt: LocalDateTime? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now(),
) {
    @PrePersist
    fun prePersist() {
        val now = LocalDateTime.now()
        createdAt = now
        updatedAt = now
    }

    @PreUpdate
    fun preUpdate() {
        updatedAt = LocalDateTime.now()
    }

    fun toDomain(): LedgerSettlement = LedgerSettlement(
        id = id,
        payerId = payerId,
        receiverId = receiverId,
        amount = amount,
        sentAt = sentAt,
        confirmedAt = confirmedAt,
    )

    companion object {
        fun fromDomain(s: LedgerSettlement): LedgerSettlementEntity = LedgerSettlementEntity(
            id = s.id,
            payerId = s.payerId,
            receiverId = s.receiverId,
            amount = s.amount,
            sentAt = s.sentAt,
            confirmedAt = s.confirmedAt,
        )
    }
}
