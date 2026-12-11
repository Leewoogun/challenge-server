package com.lwg.challenge.infra.entity.auth

import com.lwg.challenge.domain.user.User
import com.lwg.challenge.domain.user.UserStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import com.lwg.challenge.core.time.KstTime
import java.time.LocalDateTime

/**
 * users 테이블 JPA 매핑. V1__init.sql + V3 (refresh token rotation) 스키마.
 *
 * - kotlin-jpa 플러그인이 no-arg 생성자를 자동 생성.
 * - 필드는 var — JPA 가 필드 단위로 값을 채우거나 갱신.
 * - 🔴 `points`(V17) 는 **의도적으로 매핑하지 않는다** — 로그인 MERGE 가 다른 트랜잭션의 차감·지급을 옛 값으로
 *   덮지 않게. 잔액은 `PointRepository`(`PointLedgerJpaRepository` 의 native 조건부 UPDATE) 전용이다.
 */
@Entity
@Table(name = "users")
class UserEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    var id: Long? = null,

    /**
     * 탈퇴 시 NULL 이 된다 (mypage T-B2 — `V11__user_withdrawal.sql`).
     *
     * `unique = true` 는 그대로 둔다 — Postgres 는 UNIQUE 컬럼에 NULL 을 여러 개 허용하므로
     * 탈퇴자가 N명이어도 충돌하지 않고, 제약을 풀면 살아 있는 계정의 중복 가입을 막을 수 없다.
     */
    @Column(name = "kakao_id", nullable = true, unique = true)
    var kakaoId: Long?,

    @Column(name = "nickname", nullable = false, length = 50)
    var nickname: String,

    @Column(name = "profile_image_url", columnDefinition = "TEXT")
    var profileImageUrl: String? = null,

    @Column(name = "phone_number", length = 64, unique = true)
    var phoneNumber: String? = null,

    @Column(name = "phone_verified", nullable = false)
    var phoneVerified: Boolean = false,

    @Column(name = "fcm_token", columnDefinition = "TEXT")
    var fcmToken: String? = null,

    @Column(name = "status", nullable = false, length = 20)
    var status: String = UserStatus.ACTIVE.name,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: LocalDateTime = KstTime.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = KstTime.now(),

    @Column(name = "refresh_token_hash", length = 64)
    var refreshTokenHash: String? = null,

    @Column(name = "refresh_token_issued_at")
    var refreshTokenIssuedAt: LocalDateTime? = null,
) {

    @PrePersist
    fun prePersist() {
        val now = KstTime.now()
        if (createdAt == LocalDateTime.MIN) createdAt = now
        updatedAt = now
    }

    @PreUpdate
    fun preUpdate() {
        updatedAt = KstTime.now()
    }

    fun toDomain(): User = User(
        id = id,
        kakaoId = kakaoId,
        nickname = nickname,
        profileImageUrl = profileImageUrl,
        phoneNumber = phoneNumber,
        phoneVerified = phoneVerified,
        fcmToken = fcmToken,
        status = runCatching { UserStatus.valueOf(status) }.getOrDefault(UserStatus.ACTIVE),
        createdAt = createdAt,
        updatedAt = updatedAt,
        refreshTokenHash = refreshTokenHash,
        refreshTokenIssuedAt = refreshTokenIssuedAt,
    )

    companion object {
        fun fromDomain(user: User): UserEntity = UserEntity(
            id = user.id,
            kakaoId = user.kakaoId,
            nickname = user.nickname,
            profileImageUrl = user.profileImageUrl,
            phoneNumber = user.phoneNumber,
            phoneVerified = user.phoneVerified,
            fcmToken = user.fcmToken,
            status = user.status.name,
            createdAt = user.createdAt,
            updatedAt = user.updatedAt,
            refreshTokenHash = user.refreshTokenHash,
            refreshTokenIssuedAt = user.refreshTokenIssuedAt,
        )
    }
}
