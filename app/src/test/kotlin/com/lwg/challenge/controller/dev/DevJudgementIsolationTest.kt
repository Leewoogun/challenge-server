package com.lwg.challenge.controller.dev

import com.lwg.challenge.core.config.TestLoginEnabledCondition
import com.lwg.challenge.service.challenge.ChallengeJudgementRunner
import com.lwg.challenge.service.challenge.JudgementRunResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.mock.env.MockEnvironment
import java.util.function.Supplier

/**
 * 개발용 판정 즉시 실행([DevJudgementController], e2e-harness)이 **테스트 로그인과 같은 fail-closed 조건** 뒤에 있는지.
 *
 * 🔴 운영에 새 경로가 열리지 않는다는 것이 이 엔드포인트의 존재 조건이다 — 속성이 없거나 `"true"` 가 아니면
 * 컨트롤러 빈 자체가 없다(→ 404). 조건 클래스의 값 해석은 `TestLoginIsolationTest` 가 전수로 고정하므로,
 * 여기서는 **이 컨트롤러가 그 조건에 실제로 묶여 있는가**를 실제 클래스로 확인한다.
 */
class DevJudgementIsolationTest {

    private val runner: ChallengeJudgementRunner = Mockito.mock(ChallengeJudgementRunner::class.java)

    private fun contextWith(vararg props: Pair<String, String>): AnnotationConfigApplicationContext {
        val env = MockEnvironment()
        props.forEach { (k, v) -> env.setProperty(k, v) }
        return AnnotationConfigApplicationContext().apply {
            environment = env
            registerBean(ChallengeJudgementRunner::class.java, Supplier { runner })
            register(DevJudgementController::class.java)
            refresh()
        }
    }

    private fun hasController(ctx: AnnotationConfigApplicationContext) =
        ctx.getBeanNamesForType(DevJudgementController::class.java).isNotEmpty()

    @Test
    fun `속성이 없으면 컨트롤러가 생기지 않는다 (운영 기본값)`() {
        contextWith().use { assertFalse(hasController(it), "속성 미설정에서 개발용 판정 경로가 열렸다 — fail-closed 위반") }
    }

    @Test
    fun `true 가 아닌 값이면 컨트롤러가 생기지 않는다`() {
        for (value in listOf("false", "1", "yes", "on", "", "enabled")) {
            contextWith(TestLoginEnabledCondition.PROPERTY_NAME to value).use {
                assertFalse(hasController(it), "속성값 '$value' 로 개발용 판정 경로가 열렸다")
            }
        }
    }

    @Test
    fun `true 면 컨트롤러가 생기고 배치 실행기를 그대로 부른다`() {
        Mockito.`when`(runner.run()).thenReturn(JudgementRunResult(judged = 2, expired = 1, failed = 0, skipped = 3, aiRejected = 1, aiFailOpen = 0))

        contextWith(TestLoginEnabledCondition.PROPERTY_NAME to "true").use { ctx ->
            assertTrue(hasController(ctx))
            val data = ctx.getBean(DevJudgementController::class.java).judgeNow().data

            Mockito.verify(runner, Mockito.times(1)).run()
            assertEquals(DevJudgeData(judged = 2, expired = 1, failed = 0, skipped = 3, aiRejected = 1, aiFailOpen = 0), data)
        }
    }
}
