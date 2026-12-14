package com.lwg.challenge.controller.dev

import com.lwg.challenge.controller.common.BaseResponse
import com.lwg.challenge.core.config.TestLoginEnabledCondition
import com.lwg.challenge.service.challenge.ChallengeJudgementRunner
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.context.annotation.Conditional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 개발용 — 자정 판정 배치를 **지금** 한 번 돌린다 (e2e-harness 1단계, `scripts/play.sh judge`).
 *
 * ## 🔒 운영에 새 경로를 열지 않는다
 *
 * 테스트 로그인과 **같은 조건**([TestLoginEnabledCondition] — `challenge.dev.test-login.enabled=true` 일 때만)으로
 * 빈이 생긴다. 운영은 이 속성이 없어 핸들러가 존재하지 않는다(404). permitAll 도 두지 않는다 — 켜진 환경에서도
 * JWT 가 있어야 부를 수 있다(`SecurityConfig` 의 `anyRequest().authenticated()`).
 *
 * ## 왜 판정 함수를 직접 부르지 않고 배치 실행기를 부르나
 *
 * [ChallengeJudgementRunner.run] 은 스케줄러가 매일 00:05 에 부르는 **그 함수**다 — AI 판별 → 판정(정산 포함) →
 * 만료를 같은 순서로 탄다. 개발용 지름길로 판정 경로를 따로 만들면 "스크립트로 확인한 것" 이 배치 동작을
 * 보증하지 못한다. 대상 선정도 배치와 같다(`deadline <= now`) — 스크립트는 판정할 챌린지의 마감을 로컬 DB 에서
 * 과거로 당긴 뒤 이걸 부른다. 그래서 서버에 "마감 무시" 분기가 생기지 않는다.
 */
@RestController
@RequestMapping("/api/v1")
@Conditional(TestLoginEnabledCondition::class)
@Tag(name = "Dev", description = "개발용 — challenge.dev.test-login.enabled=true 인 환경에서만 존재")
class DevJudgementController(
    private val judgementRunner: ChallengeJudgementRunner,
) {

    @PostMapping("/dev/judge")
    @Operation(
        summary = "판정 배치 즉시 실행 (개발용, 조건부 존재)",
        description = "자정 배치와 같은 ChallengeJudgementRunner.run() 을 지금 실행한다. 대상은 배치와 같다 — " +
            "마감이 지난 IN_PROGRESS(판정)·PENDING(만료). 이미 실행 중이면 전부 0 이다.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun judgeNow(): DevJudgeResponse {
        val r = judgementRunner.run()
        return DevJudgeResponse(
            data = DevJudgeData(
                judged = r.judged,
                expired = r.expired,
                failed = r.failed,
                skipped = r.skipped,
                aiRejected = r.aiRejected,
                aiFailOpen = r.aiFailOpen,
            ),
        )
    }
}

data class DevJudgeResponse(
    val data: DevJudgeData,
) : BaseResponse()

data class DevJudgeData(
    val judged: Int,
    val expired: Int,
    val failed: Int,
    val skipped: Int,
    val aiRejected: Int,
    val aiFailOpen: Int,
)
