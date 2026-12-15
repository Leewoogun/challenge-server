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
 * V17 (point-bet) 데이터 이전·제약 검증.
 *
 * [ChallengeParticipantsMigrationTest] 와 같은 방식 — Spring 없이 Flyway API 로 V16 까지 올리고, 실데이터 모양의 행을 넣은 뒤
 * V17 을 적용해 한 칸씩 대조한다. 검증 대상은 SQL 파일 자체다.
 *
 * V19(point-ledger)가 지급액(100,000)·burned_point·CHECK·유니크를 바꾸므로 여기서는 **V17 까지만** 올린다 —
 * 이 클래스는 V17 파일의 검증이다. V19 이후 모양은 [PointLedgerMigrationTest].
 */
@EnabledIf(
    value = "com.lwg.challenge.integration.PointBetMigrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class PointBetMigrationTest {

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
    }

    @Test
    fun `V17 은 탈퇴자를 뺀 기존 사용자에게 1,000,000 + MIGRATION_GRANT 를 주고 기존 챌린지는 전부 TEXT 다`() {
        val url = migratedWithSeed("mig17_ok")

        connect(url).use { c ->
            // id → points | 원장(reason:amount)
            assertEquals(
                mapOf(
                    1L to "1000000|MIGRATION_GRANT:1000000",
                    2L to "1000000|MIGRATION_GRANT:1000000",
                    3L to "0|",
                ),
                rows(
                    c,
                    """
                    SELECT u.id, u.points || '|' || COALESCE(string_agg(l.reason || ':' || l.amount, ',' ORDER BY l.id), '')
                      FROM users u LEFT JOIN point_ledger l ON l.user_id = u.id
                     GROUP BY u.id, u.points
                    """.trimIndent(),
                ),
            )
            assertEquals(0, count(c, "SELECT COUNT(*) FROM point_ledger WHERE challenge_id IS NOT NULL"))

            // 기존 챌린지(진행 중·대기 중 포함) = TEXT, 문구 보존, 포인트 칸 NULL.
            assertEquals(
                mapOf(
                    10L to "TEXT|치킨 사기|null|null",
                    11L to "TEXT|커피|null|null",
                    12L to "TEXT|밥  사기|null|null",
                ),
                rows(
                    c,
                    "SELECT id, bet_type || '|' || bet_content || '|' || COALESCE(bet_point::text, 'null') || '|' || " +
                        "COALESCE(burned_point::text, 'null') FROM challenges",
                ),
            )
            assertEquals(0, count(c, "SELECT COUNT(*) FROM challenge_participants WHERE payout IS NOT NULL"))
        }
    }

    @Test
    fun `V17 제약 - DB CHECK 와 유니크가 어긋난 행을 거부한다`() {
        val url = migratedWithSeed("mig17_check")

        val rejected = listOf(
            "UPDATE users SET points = -1 WHERE id = 1",
            // 지급은 사용자당 1회 — 사유가 달라도(uq_point_ledger_grant 는 user_id 단위).
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, NULL, 'SIGNUP_GRANT', 1000000)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, NULL, 'MIGRATION_GRANT', 1)",
            // 부호
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, 10, 'BET_LOCK', 100)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, 10, 'BET_REFUND', -100)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, 10, 'BET_PAYOUT', 0)",
            // challenge_id 참조 규칙
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (2, NULL, 'BET_LOCK', -100)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (3, 10, 'SIGNUP_GRANT', 100)",
            "INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, 10, 'WEIRD', 100)",
            // 내기 조합
            "UPDATE challenges SET bet_type = 'POINT', bet_point = 100 WHERE id = 10",
            "UPDATE challenges SET bet_type = 'POINT', bet_content = NULL, bet_point = 0 WHERE id = 10",
            "UPDATE challenges SET bet_type = 'POINT', bet_content = NULL WHERE id = 10",
            "UPDATE challenges SET bet_point = 5 WHERE id = 10",
            "UPDATE challenges SET bet_content = NULL WHERE id = 10",
            "UPDATE challenges SET burned_point = 0 WHERE id = 10",
            "UPDATE challenges SET bet_type = 'POINT', bet_content = NULL, bet_point = 1, burned_point = -1 WHERE id = 10",
            "UPDATE challenge_participants SET payout = -1 WHERE challenge_id = 10",
        )
        rejected.forEach { sql ->
            connect(url).use { c -> assertThrows<Exception>(sql) { c.createStatement().execute(sql) } }
        }

        // 같은 (challenge_id, user_id, reason) 두 번은 거부 — 이중 차감 안전망.
        connect(url).use { c ->
            c.createStatement().execute("INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, 10, 'BET_LOCK', -100)")
            assertThrows<Exception> {
                c.createStatement().execute("INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (1, 10, 'BET_LOCK', -100)")
            }
        }

        // 정상 조합은 통과한다.
        connect(url).use { c ->
            c.createStatement().execute("UPDATE challenges SET bet_type = 'POINT', bet_content = NULL, bet_point = 1, burned_point = 0 WHERE id = 11")
            c.createStatement().execute("UPDATE challenge_participants SET payout = 0 WHERE challenge_id = 11")
            // challenge_id 에 FK 가 없다 — 물리 삭제된 챌린지의 원장도 남을 수 있어야 한다.
            c.createStatement().execute("INSERT INTO point_ledger (user_id, challenge_id, reason, amount) VALUES (2, 9999, 'BET_REFUND', 5)")
        }
    }

    /** 도메인 `Bet.Text` 가 빈 문구를 거부하므로, 공백뿐인 TEXT 행이 있으면 배포 전에 V17 이 멈춰야 한다(전부 롤백). */
    @Test
    fun `공백뿐인 TEXT 내기가 있으면 V17 이 RAISE 하고 전부 롤백된다 - 탭 개행 전각공백 NBSP 포함`() {
        listOf("'   '", "E'\\t'", "E' \\n '", "U&'\\3000'", "U&'\\00A0 '").forEachIndexed { i, blank ->
            val url = freshDatabase("mig17_blank_$i")
            flyway(url, target = "16").migrate()
            connect(url).use { c ->
                seed(c)
                c.createStatement().execute(
                    "INSERT INTO challenges (id, bet_content, challenge_date, deadline, status) " +
                        "VALUES (20, $blank, DATE '2026-11-01', TIMESTAMP '2026-11-02 00:00', 'PENDING')",
                )
            }

            assertThrows<Exception>("blank=$blank") { flyway(url, target = null).migrate() }

            connect(url).use { c ->
                assertFalse(tableExists(c, "point_ledger"), "blank=$blank — 원장 테이블도 롤백돼야 한다")
                assertFalse(columnExists(c, "users", "points"), "blank=$blank — points 컬럼도 롤백돼야 한다")
            }
        }
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun migratedWithSeed(name: String): String {
        val url = freshDatabase(name)
        flyway(url, target = "16").migrate()
        connect(url).use { seed(it) }
        flyway(url, target = "17").migrate()
        connect(url).use { c ->
            assertTrue(columnExists(c, "users", "points"))
            assertTrue(tableExists(c, "point_ledger"))
        }
        return url
    }

    /**
     * V16 스키마 시드 — 사용자 3명(ACTIVE · SUSPENDED · DELETED) + 상태가 다른 TEXT 챌린지 3건.
     * 12번 문구는 **안쪽 공백만 두 칸**이다 — 빈 문구 검사가 "공백 포함" 을 "공백뿐" 으로 오인하지 않는지 본다.
     */
    private fun seed(c: Connection) {
        c.createStatement().execute(
            """
            INSERT INTO users (id, kakao_id, nickname, status) VALUES
                (1, 1, '나', 'ACTIVE'), (2, 2, '수아', 'SUSPENDED'), (3, NULL, '탈퇴한 사용자', 'DELETED')
            """.trimIndent(),
        )
        c.createStatement().execute(
            """
            INSERT INTO challenges (id, bet_content, challenge_date, deadline, status, completed_at) VALUES
                (10, '치킨 사기', DATE '2026-11-01', TIMESTAMP '2026-11-02 00:00', 'IN_PROGRESS', NULL),
                (11, '커피',     DATE '2026-11-02', TIMESTAMP '2026-11-03 00:00', 'PENDING', NULL),
                (12, '밥  사기', DATE '2026-11-03', TIMESTAMP '2026-11-04 00:00', 'COMPLETED', TIMESTAMP '2026-11-04 00:05')
            """.trimIndent(),
        )
        c.createStatement().execute(
            """
            INSERT INTO challenge_participants (challenge_id, user_id, role, mission, signature_data, signed_at, outcome) VALUES
                (10, 1, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-11-01 10:00', NULL),
                (10, 2, 'OPPONENT',   'm', 's', TIMESTAMP '2026-11-01 11:00', NULL),
                (11, 1, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-11-01 10:00', NULL),
                (11, 3, 'OPPONENT',   NULL, NULL, NULL, NULL),
                (12, 2, 'CHALLENGER', 'm', 's', TIMESTAMP '2026-11-01 10:00', 'WIN'),
                (12, 1, 'OPPONENT',   'm', 's', TIMESTAMP '2026-11-01 11:00', 'LOSE')
            """.trimIndent(),
        )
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

    private fun tableExists(c: Connection, table: String): Boolean =
        count(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = '$table'") > 0
}
