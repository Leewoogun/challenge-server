package com.lwg.challenge.integration

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIf
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V19 (point-ledger T-B1) 데이터 이전·제약 검증 — **두 시드 모두** 적용·검증한다.
 *
 * - (a) 운영 모양: V16 실데이터 → V17 이 MIGRATION_GRANT 1,000,000 만 만든 상태(챌린지 원장 0).
 * - (b) 개발 모양: 포인트 판을 해 본 V18 DB — LOCK·REFUND·레거시 PAYOUT·burned_point, play.sh balance 식 임의 지급액.
 *   단순히 900,000 을 빼면 음수가 되는 사용자가 있다.
 *
 * [PointBetMigrationTest] 와 같은 방식 — Spring 없이 Flyway API 로 단계별로 올린다. 검증 대상은 SQL 파일 자체다.
 */
@EnabledIf(
    value = "com.lwg.challenge.integration.PointLedgerMigrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class PointLedgerMigrationTest {

    companion object {
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("challenge_test")
            .withUsername("test")
            .withPassword("test")

        @JvmStatic
        fun isDockerAvailable(): Boolean =
            runCatching { DockerClientFactory.instance().isDockerAvailable }.getOrDefault(false)

        @BeforeAll @JvmStatic
        fun startInfra() {
            if (!postgres.isRunning) postgres.start()
        }

        @AfterAll @JvmStatic
        fun stopInfra() {
            if (postgres.isRunning) postgres.stop()
        }

        /** 사용자별 `points|원장(reason:amount, id 순)`. */
        const val USER_LEDGER = """
            SELECT u.id, u.points || '|' || COALESCE(string_agg(l.reason || ':' || l.amount, ',' ORDER BY l.id), '')
              FROM users u LEFT JOIN point_ledger l ON l.user_id = u.id
             GROUP BY u.id, u.points
        """
    }

    // ═══ (a) 운영 모양 ═══════════════════════════════════════════════

    @Test
    fun `운영 모양 - V17 지급 1,000,000 만 있는 DB 는 전원 100,000 이 되고 탈퇴자는 그대로다`() {
        val url = freshDatabase("mig19_ops")
        flyway(url, "16").migrate()
        connect(url).use { seedOps(it) }
        flyway(url, "18").migrate()
        connect(url).use { c ->
            assertEquals(
                mapOf(1L to "1000000|MIGRATION_GRANT:1000000", 2L to "1000000|MIGRATION_GRANT:1000000", 3L to "0|"),
                rows(c, USER_LEDGER),
                "전제 — V17 직후 모양",
            )
        }

        flyway(url, null).migrate()

        connect(url).use { c ->
            assertEquals(
                mapOf(1L to "100000|MIGRATION_GRANT:100000", 2L to "100000|MIGRATION_GRANT:100000", 3L to "0|"),
                rows(c, USER_LEDGER),
            )
            assertCommonShape(c)
            assertEquals(0, count(c, "SELECT COUNT(*) FROM friend_point_balances"))
        }
    }

    // ═══ (b) 개발 모양 ═══════════════════════════════════════════════

    /**
     * 지급 보정 규칙 `G' = GREATEST(100000, G − S)` — S 현재 잔액, G 지급액:
     * - A: G 1,000,000 · S 50,000 (950,000 잃음) → G' 950,000, 잔액 0 (그냥 빼면 −850,000)
     * - B: G 1,000,000 · S 1,949,000 → G' 100,000, 잔액 1,049,000 (레거시 PAYOUT 그대로)
     * - C: G 1,000,000 · S 994,000 (5,000 묶임) → G' 100,000, 잔액 94,000
     * - D: G 5,000(play.sh balance 식) · S 0 (5,000 묶임) → G' 100,000, 잔액 95,000
     * - E: 탈퇴자, 지급 행 없음 → 그대로 0
     */
    @Test
    fun `개발 모양 - 베팅 기록이 있는 DB 도 실패하지 않고 사용자별 points = Σ원장 을 지키며 음수가 없다`() {
        val url = freshDatabase("mig19_dev")
        flyway(url, "18").migrate()
        connect(url).use { seedDev(it) }

        flyway(url, null).migrate()

        connect(url).use { c ->
            assertEquals(
                mapOf(
                    11L to "0|MIGRATION_GRANT:950000,BET_LOCK:-950000",
                    12L to "1049000|MIGRATION_GRANT:100000,BET_LOCK:-950000,BET_PAYOUT:1900000,BET_LOCK:-1000",
                    13L to "94000|MIGRATION_GRANT:100000,BET_LOCK:-1000,BET_LOCK:-5000,BET_LOCK:-30000,BET_REFUND:30000",
                    14L to "95000|SIGNUP_GRANT:100000,BET_LOCK:-5000",
                    15L to "0|",
                ),
                rows(c, USER_LEDGER),
            )
            assertCommonShape(c)
            // 레거시 BET_PAYOUT 은 남는다(지우면 잔액 = Σ원장 이 깨진다). 진행 중 판의 묶인 몫도 그대로.
            assertEquals(1, count(c, "SELECT COUNT(*) FROM point_ledger WHERE reason = 'BET_PAYOUT'"))
            assertEquals(2, count(c, "SELECT COUNT(*) FROM point_ledger WHERE challenge_id = 32 AND reason = 'BET_LOCK'"))
            // 참가자 payout 값은 손대지 않는다(레거시 판의 기록).
            assertEquals(mapOf(11L to "0", 12L to "1900000"), rows(c, "SELECT user_id, payout::text FROM challenge_participants WHERE challenge_id = 30"))
        }
    }

    /** 검증 블록이 실제로 롤백시키는지 — points ≠ Σ원장 인 깨진 DB 는 V19 가 RAISE 하고 1~7 이 전부 되돌아간다. */
    @Test
    fun `잔액과 원장이 어긋난 DB 는 V19 가 RAISE 하고 전부 롤백된다`() {
        val url = freshDatabase("mig19_drift")
        flyway(url, "16").migrate()
        connect(url).use { seedOps(it) }
        flyway(url, "18").migrate()
        connect(url).use { it.createStatement().execute("UPDATE users SET points = points + 1 WHERE id = 1") }

        assertThrows<Exception> { flyway(url, null).migrate() }

        connect(url).use { c ->
            assertFalse(columnExists(c, "point_ledger", "counterparty_user_id"), "1번 컬럼도 롤백")
            assertTrue(columnExists(c, "challenges", "burned_point"), "5번 삭제도 롤백")
            assertEquals(0, count(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'point_settlements'"))
            assertEquals(1, count(c, "SELECT COUNT(*) FROM point_ledger WHERE user_id = 1 AND amount = 1000000"), "지급 보정도 롤백")
        }
    }

    // ═══ 제약 ═══════════════════════════════════════════════════════

    @Test
    fun `V19 제약 - 사유 부호 상대방 유니크 CHECK 가 어긋난 행을 거부하고 정상 조합은 통과한다`() {
        val url = freshDatabase("mig19_check")
        flyway(url, "18").migrate()
        connect(url).use { seedDev(it) }
        flyway(url, null).migrate()

        // 11·12·13 사이의 행. 원장 INSERT 는 잔액을 건드리지 않는다(제약만 본다).
        connect(url).use { c ->
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (12, 31, 'BET_RELEASE', 1000)")
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (12, 31, 'BET_TRANSFER', 500, 13)")
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (12, 31, 'BET_TRANSFER', 500, 11)")
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (13, 31, 'BET_TRANSFER', -500, 12)")
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, 31, 'BET_TRANSFER', -500, 12)")
            // SETTLE 은 같은 쌍이 여러 번 한다(유니크 없음).
            repeat(2) {
                exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (12, NULL, 'SETTLE', -100, 13)")
                exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (13, NULL, 'SETTLE', 100, 12)")
            }
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, NULL, 'FORFEIT', -1, 12)")
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (12, NULL, 'FORFEIT', 1, 11)")
            // 물리 삭제된 챌린지의 행도 남을 수 있다(FK 없음).
            exec(c, "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (13, 9999, 'BET_RELEASE', 5)")
        }

        val rejected = listOf(
            // 사유·부호
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (11, 31, 'WEIRD', 1)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, 30, 'BET_TRANSFER', 0, 12)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (11, 30, 'BET_RELEASE', -1)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (11, 30, 'BET_LOCK', 1)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, NULL, 'SETTLE', 0, 12)",
            // 상대방 규칙
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (11, 30, 'BET_TRANSFER', 1)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, 30, 'BET_RELEASE', 1, 12)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, 30, 'BET_TRANSFER', 1, 11)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, 30, 'BET_TRANSFER', 1, 99999)",
            // challenge_id 규칙
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, 30, 'SETTLE', 1, 12)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, NULL, 'BET_TRANSFER', 1, 12)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (11, NULL, 'BET_RELEASE', 1)",
            // 유니크 — RELEASE 1회 · 쌍당 TRANSFER 1행 · 지급 1회 · FORFEIT 쌍당 1회 · LOCK 1회(유지)
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (12, 31, 'BET_RELEASE', 1000)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (12, 31, 'BET_TRANSFER', 1, 13)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (12, NULL, 'SIGNUP_GRANT', 1)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount, counterparty_user_id) VALUES (11, NULL, 'FORFEIT', -1, 12)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (12, 31, 'BET_LOCK', -1000)",
            // burned_point 는 없다
            "UPDATE challenges SET burned_point = 0 WHERE id = 31",
            // 정산 이력
            "INSERT INTO point_settlements (payer_id, receiver_id, amount, sent_at) VALUES (11, 12, 0, LOCALTIMESTAMP)",
            "INSERT INTO point_settlements (payer_id, receiver_id, amount, sent_at) VALUES (11, 11, 5, LOCALTIMESTAMP)",
            "INSERT INTO point_settlements (payer_id, receiver_id, amount) VALUES (11, 12, 5)",
        )
        rejected.forEach { sql -> connect(url).use { c -> assertThrows<Exception>(sql) { exec(c, sql) } } }

        // L19 — 잔액 음수는 DB 가 막지 않는다(SETTLE 받는 쪽만 음수로 내리는 것은 코드 경계). 되돌려 둔다.
        connect(url).use { c ->
            exec(c, "UPDATE users SET points = points - 2000000 WHERE id = 11")
            assertEquals(1, count(c, "SELECT COUNT(*) FROM users WHERE id = 11 AND points < 0"))
            exec(c, "UPDATE users SET points = points + 2000000 WHERE id = 11")
        }

        // 쌍당 미확정 1건 — 방향과 무관. 확정된 행은 몇 개든 된다.
        connect(url).use { c ->
            exec(c, "INSERT INTO point_settlements (payer_id, receiver_id, amount, sent_at) VALUES (13, 12, 100, LOCALTIMESTAMP)")
            assertThrows<Exception> { exec(c, "INSERT INTO point_settlements (payer_id, receiver_id, amount, sent_at) VALUES (13, 12, 200, LOCALTIMESTAMP)") }
        }
        connect(url).use { c ->
            assertThrows<Exception> { exec(c, "INSERT INTO point_settlements (payer_id, receiver_id, amount, sent_at) VALUES (12, 13, 200, LOCALTIMESTAMP)") }
        }
        connect(url).use { c ->
            exec(c, "INSERT INTO point_settlements (payer_id, receiver_id, amount, confirmed_at) VALUES (13, 12, 100, LOCALTIMESTAMP)")
            exec(c, "INSERT INTO point_settlements (payer_id, receiver_id, amount, sent_at, confirmed_at) VALUES (12, 13, 100, LOCALTIMESTAMP, LOCALTIMESTAMP)")
            exec(c, "UPDATE point_settlements SET confirmed_at = LOCALTIMESTAMP WHERE confirmed_at IS NULL")
            exec(c, "INSERT INTO point_settlements (payer_id, receiver_id, amount, sent_at) VALUES (12, 13, 300, LOCALTIMESTAMP)")
        }

        // 뷰 = 상대방 행 합, 쌍마다 (u,f) = −(f,u).
        connect(url).use { c ->
            assertEquals(
                mapOf("11>12" to -501L, "12>11" to 501L, "12>13" to 300L, "13>12" to -300L),
                buildMap {
                    c.createStatement().executeQuery("SELECT user_id, friend_id, balance FROM friend_point_balances").use { rs ->
                        while (rs.next()) put("${rs.getLong(1)}>${rs.getLong(2)}", rs.getLong(3))
                    }
                },
            )
        }
    }

    // ─── helpers ─────────────────────────────────────────────────

    /** 두 시드 공통 — 스키마 모양 + 불변식(points = Σ원장, 보정 결과 ≥ 0) + L19 CHECK 삭제. */
    private fun assertCommonShape(c: Connection) {
        assertTrue(columnExists(c, "point_ledger", "counterparty_user_id"))
        assertFalse(columnExists(c, "challenges", "burned_point"), "소멸 컬럼 삭제")
        assertTrue(count(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'point_settlements'") == 1)
        assertTrue(count(c, "SELECT COUNT(*) FROM information_schema.views WHERE table_name = 'friend_point_balances'") == 1)
        assertEquals(
            0,
            count(c, "SELECT COUNT(*) FROM users u WHERE u.points <> (SELECT COALESCE(SUM(l.amount), 0) FROM point_ledger l WHERE l.user_id = u.id)"),
            "불변식 4 — points = Σ원장",
        )
        assertEquals(0, count(c, "SELECT COUNT(*) FROM users WHERE points < 0"), "보정 결과는 음수가 없다")
        // L19 — 잔액 음수 허용(SETTLE 받는 쪽). V17 CHECK 는 지워졌고 경계는 코드(PointRepository 포트 분리)가 지킨다.
        assertEquals(
            0,
            count(c, "SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_name = 'users' AND constraint_name = 'ck_users_points_non_negative'"),
            "L19 — ck_users_points_non_negative 삭제",
        )
        assertEquals(0, count(c, "SELECT COUNT(*) FROM point_ledger WHERE reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT') AND amount < 100000"))
    }

    /** V16 스키마 시드 — 사용자 3명(ACTIVE · SUSPENDED · DELETED) + TEXT 챌린지 1건. [PointBetMigrationTest] 와 같은 모양. */
    private fun seedOps(c: Connection) {
        exec(c, "INSERT INTO users (id, kakao_id, nickname, status) VALUES (1, 1, '나', 'ACTIVE'), (2, 2, '수아', 'SUSPENDED'), (3, NULL, '탈퇴한 사용자', 'DELETED')")
        exec(c, "INSERT INTO challenges (id, bet_content, challenge_date, deadline, status) VALUES (10, '치킨', DATE '2026-11-01', TIMESTAMP '2026-11-02 00:00', 'IN_PROGRESS')")
        exec(
            c,
            "INSERT INTO challenge_participants (challenge_id, user_id, role, mission, signature_data, signed_at) VALUES " +
                "(10, 1, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-11-01 10:00'), (10, 2, 'OPPONENT', 'm', 's', TIMESTAMP '2026-11-01 11:00')",
        )
    }

    /**
     * V18 스키마 개발 시드 — point-bet 규칙으로 판을 해 본 DB. points = Σ원장 이 성립하게 넣는다.
     * - 30: 950,000 1:1, A 패 · B 승(레거시 BET_PAYOUT 1,900,000)
     * - 31: 1,000 1:1, B·C 전원 실패 → 소멸 2,000(burned_point)
     * - 32: 5,000 진행 중, C·D 묶임
     * - 33: 30,000 파기, C 환불
     */
    private fun seedDev(c: Connection) {
        exec(
            c,
            "INSERT INTO users (id, kakao_id, nickname, status, points) VALUES " +
                "(11, 11, 'A', 'ACTIVE', 50000), (12, 12, 'B', 'ACTIVE', 1949000), (13, 13, 'C', 'ACTIVE', 994000), " +
                "(14, 14, 'D', 'ACTIVE', 0), (15, NULL, '탈퇴한 사용자', 'DELETED', 0)",
        )
        exec(
            c,
            "INSERT INTO challenges (id, bet_type, bet_content, bet_point, burned_point, challenge_date, deadline, status, completed_at) VALUES " +
                "(30, 'POINT', NULL, 950000, 0,    DATE '2026-12-01', TIMESTAMP '2026-12-02 00:00', 'COMPLETED', TIMESTAMP '2026-12-02 00:05'), " +
                "(31, 'POINT', NULL, 1000,   2000, DATE '2026-12-01', TIMESTAMP '2026-12-02 00:00', 'COMPLETED', TIMESTAMP '2026-12-02 00:05'), " +
                "(32, 'POINT', NULL, 5000,   NULL, DATE '2026-12-14', TIMESTAMP '2026-12-15 00:00', 'IN_PROGRESS', NULL), " +
                "(33, 'POINT', NULL, 30000,  NULL, DATE '2026-12-14', TIMESTAMP '2026-12-15 00:00', 'REJECTED', NULL)",
        )
        exec(
            c,
            "INSERT INTO challenge_participants (challenge_id, user_id, role, mission, signature_data, signed_at, outcome, payout) VALUES " +
                "(30, 11, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-12-01 10:00', 'LOSE', 0), " +
                "(30, 12, 'OPPONENT',   'm', 's', TIMESTAMP '2026-12-01 11:00', 'WIN', 1900000), " +
                "(31, 12, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-12-01 10:00', 'BOTH_LOSE', 0), " +
                "(31, 13, 'OPPONENT',   'm', 's', TIMESTAMP '2026-12-01 11:00', 'BOTH_LOSE', 0), " +
                "(32, 13, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-12-14 10:00', NULL, NULL), " +
                "(32, 14, 'OPPONENT',   'm', 's', TIMESTAMP '2026-12-14 11:00', NULL, NULL), " +
                "(33, 13, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-12-14 10:00', NULL, NULL)",
        )
        exec(c, "UPDATE challenge_participants SET rejected = FALSE")
        exec(
            c,
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES " +
                "(11, NULL, 'MIGRATION_GRANT', 1000000), (12, NULL, 'MIGRATION_GRANT', 1000000), (13, NULL, 'MIGRATION_GRANT', 1000000), " +
                "(14, NULL, 'SIGNUP_GRANT', 5000), " +
                "(11, 30, 'BET_LOCK', -950000), (12, 30, 'BET_LOCK', -950000), (12, 30, 'BET_PAYOUT', 1900000), " +
                "(12, 31, 'BET_LOCK', -1000), (13, 31, 'BET_LOCK', -1000), " +
                "(13, 32, 'BET_LOCK', -5000), (14, 32, 'BET_LOCK', -5000), " +
                "(13, 33, 'BET_LOCK', -30000), (13, 33, 'BET_REFUND', 30000)",
        )
    }

    private fun exec(c: Connection, sql: String) {
        c.createStatement().execute(sql)
    }

    private fun freshDatabase(name: String): String {
        connect(postgres.jdbcUrl).use { it.createStatement().execute("CREATE DATABASE $name") }
        return postgres.jdbcUrl.replace("/challenge_test", "/$name")
    }

    private fun flyway(url: String, target: String?): Flyway =
        Flyway.configure()
            .dataSource(url, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .apply { if (target != null) target(MigrationVersion.fromVersion(target)) }
            .load()

    private fun connect(url: String): Connection = DriverManager.getConnection(url, postgres.username, postgres.password)

    private fun count(c: Connection, sql: String): Int =
        c.createStatement().executeQuery(sql).use { it.next(); it.getInt(1) }

    private fun rows(c: Connection, sql: String): Map<Long, String> =
        c.createStatement().executeQuery(sql).use { rs ->
            buildMap { while (rs.next()) put(rs.getLong(1), rs.getString(2)) }
        }

    private fun columnExists(c: Connection, table: String, column: String): Boolean = count(
        c,
        "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = '$table' AND column_name = '$column'",
    ) > 0
}
