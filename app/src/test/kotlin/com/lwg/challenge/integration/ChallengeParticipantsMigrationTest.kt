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
 * V15 데이터 이전 검증 (group-challenge-schema T-B3).
 *
 * **옛 스키마(V14)에 실데이터 형태의 행을 직접 넣고 → V15 를 적용 → 참가자 행을 한 칸씩 대조**한다.
 * Spring 컨텍스트를 띄우지 않는다 — 검증 대상이 SQL 파일 자체라 Flyway API 로 버전을 끊어 적용한다.
 *
 * 시드는 1:1 의 모든 상태(PENDING / IN_PROGRESS / COMPLETED 4결과 / 기권 / EXPIRED / REJECTED /
 * 계약서 없는 옛 행)를 담고, 🔴 **신청자/상대 방향을 섞는다** — 같은 사용자(1)가 어떤 행에선 신청자,
 * 어떤 행에선 상대다. 한 방향만 시드하면 CHALLENGER/OPPONENT 매핑을 뒤바꿔도 이 테스트가 초록이다.
 */
@EnabledIf(
    value = "com.lwg.challenge.integration.ChallengeParticipantsMigrationTest#isDockerAvailable",
    disabledReason = "Docker 데몬이 필요합니다 (Testcontainers Postgres).",
)
class ChallengeParticipantsMigrationTest {

    companion object {
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("challenge_test")
            .withUsername("test")
            .withPassword("test")

        @JvmStatic
        fun isDockerAvailable(): Boolean =
            runCatching { DockerClientFactory.instance().isDockerAvailable }.getOrDefault(false)

        @BeforeAll
        @JvmStatic
        fun startInfra() {
            if (!postgres.isRunning) postgres.start()
        }

        @AfterAll
        @JvmStatic
        fun stopInfra() {
            if (postgres.isRunning) postgres.stop()
        }

        private const val SIG_A = """{"v":1,"g":1000,"s":[[1,2,3,4]]}"""
        private const val SIG_B = """{"v":1,"g":1000,"s":[[5,6,7,8]]}"""
    }

    @Test
    fun `V15 는 챌린지 1건을 참가자 2행으로 손실 없이 옮기고 옛 컬럼을 지운다`() {
        val url = freshDatabase("mig_ok")
        flyway(url, target = "14").migrate()
        connect(url).use { seedLegacy(it) }

        flyway(url, target = null).migrate()

        connect(url).use { c ->
            // (challenge_id, user_id) → role | mission | signature | signed_at | outcome | forfeited
            val expected = mapOf(
                (1L to 1L) to "CHALLENGER|m1|$SIG_A|2026-11-01 10:00:00|null|false",
                (1L to 2L) to "OPPONENT|null|null|null|null|false",
                (2L to 2L) to "CHALLENGER|m2c|$SIG_A|2026-11-01 10:00:00|null|false",
                (2L to 1L) to "OPPONENT|m2o|$SIG_B|2026-11-01 11:00:00|null|false",
                (3L to 1L) to "CHALLENGER|m|$SIG_A|2026-11-01 10:00:00|WIN|false",
                (3L to 2L) to "OPPONENT|m|$SIG_B|2026-11-01 11:00:00|LOSE|false",
                (4L to 2L) to "CHALLENGER|m|$SIG_A|2026-11-01 10:00:00|LOSE|false",
                (4L to 1L) to "OPPONENT|m|$SIG_B|2026-11-01 11:00:00|WIN|false",
                (5L to 1L) to "CHALLENGER|m|$SIG_A|2026-11-01 10:00:00|DRAW|false",
                (5L to 2L) to "OPPONENT|m|$SIG_B|2026-11-01 11:00:00|DRAW|false",
                (6L to 2L) to "CHALLENGER|m|$SIG_A|2026-11-01 10:00:00|BOTH_LOSE|false",
                (6L to 1L) to "OPPONENT|m|$SIG_B|2026-11-01 11:00:00|BOTH_LOSE|false",
                // 기권: 상대(1)가 기권 → 신청자(2) 승
                (7L to 2L) to "CHALLENGER|m|$SIG_A|2026-11-01 10:00:00|WIN|false",
                (7L to 1L) to "OPPONENT|m|$SIG_B|2026-11-01 11:00:00|LOSE|true",
                (8L to 1L) to "CHALLENGER|m|$SIG_A|2026-11-01 10:00:00|null|false",
                (8L to 3L) to "OPPONENT|null|null|null|null|false",
                (9L to 3L) to "CHALLENGER|m|$SIG_A|2026-11-01 10:00:00|null|false",
                (9L to 1L) to "OPPONENT|null|null|null|null|false",
                // 계약서가 없던 옛 행 (soul-oath 이전) — 서명 NULL 로 옮긴다
                (10L to 1L) to "CHALLENGER|m|null|null|WIN|false",
                (10L to 3L) to "OPPONENT|m|null|null|LOSE|false",
            )
            val actual = c.createStatement().executeQuery(
                """
                SELECT challenge_id, user_id, role, mission, signature_data,
                       to_char(signed_at, 'YYYY-MM-DD HH24:MI:SS') AS signed_at, outcome, forfeited
                  FROM challenge_participants
                """.trimIndent(),
            ).use { rs ->
                buildMap {
                    while (rs.next()) {
                        put(
                            rs.getLong("challenge_id") to rs.getLong("user_id"),
                            listOf("role", "mission", "signature_data", "signed_at", "outcome")
                                .joinToString("|") { rs.getString(it) ?: "null" } + "|" + rs.getBoolean("forfeited"),
                        )
                    }
                }
            }
            assertEquals(expected, actual)

            assertFalse(columnExists(c, "challenges", "challenger_id"))
            assertFalse(columnExists(c, "challenges", "result"))
            assertFalse(columnExists(c, "challenges", "forfeited_by"))
            assertFalse(columnExists(c, "contracts", "challenger_signature_data"))
            assertFalse(tableExists(c, "friend_records"))
            assertFalse(indexExists(c, "uq_challenges_active_pair_date"))
            // 계약서 행 자체는 그대로다 — 상세의 contract=null 여부가 이 존재로 정해진다
            assertEquals(9, count(c, "SELECT COUNT(*) FROM contracts"))
        }
    }

    @Test
    fun `모르는 result 값이 있으면 V15 가 RAISE 하고 전부 롤백된다`() {
        val url = freshDatabase("mig_bad")
        flyway(url, target = "14").migrate()
        connect(url).use { c ->
            seedUsers(c)
            c.createStatement().execute(
                """
                INSERT INTO challenges (id, challenger_id, opponent_id, challenger_mission, opponent_mission,
                                        bet_content, challenge_date, deadline, status, result, completed_at)
                VALUES (1, 1, 2, 'm', 'm', 'b', '2026-11-01', '2026-11-02 00:00', 'COMPLETED', 'WEIRD', '2026-11-02 00:05')
                """.trimIndent(),
            )
        }

        assertThrows<Exception> { flyway(url, target = null).migrate() }

        connect(url).use { c ->
            assertTrue(columnExists(c, "challenges", "challenger_id"), "옛 컬럼이 그대로여야 한다")
            assertFalse(tableExists(c, "challenge_participants"), "참가자 테이블도 롤백돼야 한다")
            assertTrue(tableExists(c, "friend_records"))
        }
    }

    /**
     * V16 (group-challenge) — 거절 표지 백필 + 거절 시 규칙 기본값. V15 를 거친 실데이터 모양 위에서 돈다.
     *
     * 🔴 백필이 없으면 기존 1:1 거절 건의 상대가 *"응답 대기"* 로 읽힌다(서명도 거절도 아님). 거절한 사람 =
     * `REJECTED` 챌린지의 서명 없는 OPPONENT — 9번 한 건이다. 만료(8번)의 상대는 응답하지 않았으므로 대기 그대로다.
     */
    @Test
    fun `V16 은 기존 REJECTED 1대1 의 상대만 거절로 백필하고 규칙은 전부 CANCEL_ALL 이다`() {
        val url = freshDatabase("mig_v16")
        flyway(url, target = "14").migrate()
        connect(url).use { seedLegacy(it) }
        flyway(url, target = "15").migrate()
        connect(url).use { c -> assertFalse(columnExists(c, "challenge_participants", "rejected")) }

        // V16 까지만 — reject_rule 은 V18(G29)에서 지워지므로 V16 의 기본값은 V16 시점에 본다.
        flyway(url, target = "16").migrate()
        connect(url).use { c ->
            assertEquals(10, count(c, "SELECT COUNT(*) FROM challenges WHERE reject_rule = 'CANCEL_ALL'"))
        }

        flyway(url, target = null).migrate()

        connect(url).use { c ->
            assertEquals(1, count(c, "SELECT COUNT(*) FROM challenge_participants WHERE rejected"))
            assertEquals(
                1,
                count(c, "SELECT COUNT(*) FROM challenge_participants WHERE rejected AND challenge_id = 9 AND user_id = 1 AND role = 'OPPONENT'"),
            )
            assertEquals(0, count(c, "SELECT COUNT(*) FROM challenge_participants WHERE rejected AND signed_at IS NOT NULL"))
            // V18 (G29) — 거절 규칙 고정. 백필은 남고 규칙 컬럼만 사라진다.
            assertFalse(columnExists(c, "challenges", "reject_rule"))
        }
    }

    /**
     * V18 (G29 거절 규칙 고정) — `reject_rule` 컬럼과 `ck_challenges_reject_rule` 제약이 지워지고 기존 행은 그대로다.
     * V16 은 머지된 파일이라 수정하지 않고 새 버전으로 지운다.
     */
    @Test
    fun `V18 은 reject_rule 컬럼과 CHECK 를 지우고 기존 챌린지 행을 보존한다`() {
        val url = freshDatabase("mig_v18")
        flyway(url, target = "14").migrate()
        connect(url).use { seedLegacy(it) }
        flyway(url, target = "17").migrate()
        connect(url).use { c ->
            assertTrue(columnExists(c, "challenges", "reject_rule"))
            assertEquals(1, count(c, "SELECT COUNT(*) FROM pg_constraint WHERE conname = 'ck_challenges_reject_rule'"))
        }

        flyway(url, target = null).migrate()

        connect(url).use { c ->
            assertFalse(columnExists(c, "challenges", "reject_rule"))
            assertEquals(0, count(c, "SELECT COUNT(*) FROM pg_constraint WHERE conname = 'ck_challenges_reject_rule'"))
            assertEquals(10, count(c, "SELECT COUNT(*) FROM challenges"))
            assertEquals(20, count(c, "SELECT COUNT(*) FROM challenge_participants"))
            assertEquals(1, count(c, "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '18' AND success"))
        }
    }

    /** 서명한 사람은 거절할 수 없다 — DB 가 마지막 방어선이다(서명한 맹세는 무를 수 없다). */
    @Test
    fun `V16 CHECK 는 서명과 거절이 함께 참인 행을 막는다`() {
        val url = freshDatabase("mig_v16_check")
        flyway(url, target = "14").migrate()
        connect(url).use { seedLegacy(it) }
        flyway(url, target = null).migrate()

        connect(url).use { c ->
            assertThrows<Exception> {
                c.createStatement().execute("UPDATE challenge_participants SET rejected = TRUE WHERE challenge_id = 2 AND role = 'OPPONENT'")
            }
        }
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun seedUsers(c: Connection) {
        c.createStatement().execute(
            "INSERT INTO users (id, kakao_id, nickname) VALUES (1, 1, '나'), (2, 2, '수아'), (3, 3, '민수')",
        )
    }

    /** V14 스키마에 직접 넣는다 — 앱 코드는 이미 V15 기준이라 옛 컬럼에 쓸 수 없다. */
    private fun seedLegacy(c: Connection) {
        seedUsers(c)
        // id, challenger, opponent, challenger_mission, opponent_mission, status, result, forfeited_by
        // challenge_date 는 행마다 다르다 — V14 에는 uq_challenges_active_pair_date 가 아직 살아 있다.
        val rows = listOf(
            "(1, 1, 2, 'm1', NULL, 'PENDING', NULL, NULL)",
            "(2, 2, 1, 'm2c', 'm2o', 'IN_PROGRESS', NULL, NULL)",
            "(3, 1, 2, 'm', 'm', 'COMPLETED', 'CHALLENGER_WIN', NULL)",
            "(4, 2, 1, 'm', 'm', 'COMPLETED', 'OPPONENT_WIN', NULL)",
            "(5, 1, 2, 'm', 'm', 'COMPLETED', 'DRAW', NULL)",
            "(6, 2, 1, 'm', 'm', 'COMPLETED', 'BOTH_LOSE', NULL)",
            "(7, 2, 1, 'm', 'm', 'COMPLETED', 'CHALLENGER_WIN', 1)",
            "(8, 1, 3, 'm', NULL, 'EXPIRED', NULL, NULL)",
            "(9, 3, 1, 'm', NULL, 'REJECTED', NULL, NULL)",
            "(10, 1, 3, 'm', 'm', 'COMPLETED', 'CHALLENGER_WIN', NULL)",
        )
        c.createStatement().execute(
            """
            INSERT INTO challenges (id, challenger_id, opponent_id, challenger_mission, opponent_mission,
                                    status, result, forfeited_by, bet_content, challenge_date, deadline, completed_at)
            SELECT v.*, 'b', DATE '2026-11-01' + v.id, TIMESTAMP '2026-11-02 00:00',
                   CASE WHEN v.status = 'COMPLETED' THEN TIMESTAMP '2026-11-02 00:05' END
              FROM (VALUES ${rows.joinToString(", ")})
                AS v(id, challenger_id, opponent_id, challenger_mission, opponent_mission, status, result, forfeited_by)
            """.trimIndent(),
        )
        // 계약서: 챌린지 1~9 (10 은 soul-oath 이전이라 없다). 상대 서명은 수락된 건(2~7)만.
        c.createStatement().execute(
            """
            INSERT INTO contracts (challenge_id, content, challenger_signature_data, challenger_signed_at,
                                   opponent_signature_data, opponent_signed_at, is_finalized)
            SELECT id, 'c', '$SIG_A', TIMESTAMP '2026-11-01 10:00',
                   CASE WHEN id BETWEEN 2 AND 7 THEN '$SIG_B' END,
                   CASE WHEN id BETWEEN 2 AND 7 THEN TIMESTAMP '2026-11-01 11:00' END,
                   id BETWEEN 2 AND 7
              FROM challenges WHERE id <= 9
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

    private fun columnExists(c: Connection, table: String, column: String): Boolean = count(
        c,
        "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = '$table' AND column_name = '$column'",
    ) > 0

    private fun tableExists(c: Connection, table: String): Boolean =
        count(c, "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = '$table'") > 0

    private fun indexExists(c: Connection, index: String): Boolean =
        count(c, "SELECT COUNT(*) FROM pg_indexes WHERE indexname = '$index'") > 0
}
