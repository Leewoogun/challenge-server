package com.lwg.challenge.service.point

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 🔴 point-ledger L19 경계 — "잔액이 0 이상에서 음수로 내려갈 수 있는 경로는 SETTLE(받는 쪽) 하나뿐" 을 **소스 구조**로 고정한다.
 *
 * DB CHECK(`points >= 0`)를 V19 에서 지웠으므로 경계는 포트 메서드 분리(`PointRepository` KDoc "잔액 경계")가 지킨다.
 * 이 테스트는 그 분리를 아무도 우회하지 못하게 호출부를 센다:
 * - 무조건 차감 `debitSettleReceiver` 를 부르는 main 소스는 `LedgerService`(받았어요 확정) 하나뿐
 * - 새 음수 금지 차감 `debitTransferPayer` 를 부르는 main 소스는 `PointService`(판 종료 정산) 하나뿐
 * - 조건 없는 UPDATE 문장(`subtractPointsUnconditionally`)을 부르는 곳은 어댑터의 `debitSettleReceiver` 하나뿐
 *
 * 동작(누적합 I1)은 [PointServiceTest]·`PointLifecycleE2ETest` 가 본다. 여기는 "다른 곳에서 부르기 시작하면 깨진다" 는 경보다.
 */
class NegativeBalanceBoundaryTest {

    /** service 모듈 기준 프로젝트 루트(Gradle 테스트 작업 디렉터리 = 모듈 디렉터리). */
    private val root: File = File("..").canonicalFile

    private fun mainSources(): List<File> =
        root.walkTopDown()
            .onEnter { it.name != "build" && !it.name.startsWith(".") && it.name != "test" }
            .filter { it.isFile && it.extension == "kt" && it.path.contains("${File.separator}src${File.separator}main${File.separator}") }
            .toList()

    /** [symbol] 을 **호출**하는 main 소스 파일 이름(선언·KDoc 줄 제외). */
    private fun callersOf(symbol: String): Set<String> =
        mainSources().filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                !t.startsWith("*") && !t.startsWith("/") && !t.startsWith("fun ") && !t.startsWith("override fun ") &&
                    Regex("""\.$symbol\(""").containsMatchIn(t)
            }
        }.map { it.name }.toSet()

    @Test
    fun `소스 루트를 찾는다 (경로가 바뀌면 이 테스트가 조용히 통과하지 않게)`() {
        val names = mainSources().map { it.name }.toSet()
        assertTrue("PointRepository.kt" in names && "PointRepositoryImpl.kt" in names && "LedgerService.kt" in names, "main 소스 탐색 실패: $root")
    }

    @Test
    fun `무조건 차감(SETTLE 받는 쪽)을 부르는 곳은 LedgerService 하나뿐`() {
        assertEquals(setOf("LedgerService.kt"), callersOf("debitSettleReceiver"))
    }

    @Test
    fun `판 종료 낸 사람 차감을 부르는 곳은 PointService 하나뿐`() {
        assertEquals(setOf("PointService.kt"), callersOf("debitTransferPayer"))
    }

    @Test
    fun `조건 없는 UPDATE 문장은 어댑터의 debitSettleReceiver 에서만 부른다`() {
        assertEquals(setOf("PointRepositoryImpl.kt"), callersOf("subtractPointsUnconditionally"))
        val impl = mainSources().single { it.name == "PointRepositoryImpl.kt" }.readText()
        val body = impl.substringAfter("override fun debitSettleReceiver(").substringBefore("override fun ")
        assertTrue("subtractPointsUnconditionally(" in body, "무조건 UPDATE 는 debitSettleReceiver 안에 있어야 한다")
        assertEquals(1, Regex("""subtractPointsUnconditionally\(""").findAll(impl).count(), "어댑터에서 한 번만")
    }

    @Test
    fun `조건부 change 는 SETTLE·BET_TRANSFER 차감을 거부한다 (어댑터 가드)`() {
        val impl = mainSources().single { it.name == "PointRepositoryImpl.kt" }.readText()
        val change = impl.substringAfter("override fun change(").substringBefore("override fun ")
        assertTrue("require(amount > 0 || !reason.hasDedicatedDebit)" in change, "change 의 L19 가드가 빠졌다")
    }
}
