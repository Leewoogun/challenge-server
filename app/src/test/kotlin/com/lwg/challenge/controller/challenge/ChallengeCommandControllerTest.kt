package com.lwg.challenge.controller.challenge

import com.lwg.challenge.domain.challenge.result
import com.lwg.challenge.domain.challenge.opponent
import com.fasterxml.jackson.databind.ObjectMapper
import com.lwg.challenge.controller.common.exception.GlobalExceptionHandler
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import com.lwg.challenge.domain.challenge.oneOnOne
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.service.challenge.BetEligibilityItemView
import com.lwg.challenge.service.challenge.BetEligibilityView
import com.lwg.challenge.service.challenge.ChallengeCommandService
import com.lwg.challenge.service.challenge.PersonView
import com.lwg.challenge.service.challenge.ReceivedChallengeView
import com.lwg.challenge.service.challenge.ChallengeDetailService
import com.lwg.challenge.service.challenge.ChallengeForfeitService
import com.lwg.challenge.service.challenge.ForfeitView
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * ChallengeCommandController 슬라이스 테스트 (challenge-create T-B4).
 *
 * - `@WebMvcTest` 로 컨트롤러 + GlobalExceptionHandler 만 로드 (DB 불필요).
 * - `addFilters=false` 로 SecurityFilterChain 우회. SecurityContext 에 직접 principal=Long 주입.
 * - `ChallengeCommandService` 는 mock — 비즈니스 분기는 `ChallengeCommandServiceTest` 가 커버한다.
 *
 * **이 테스트의 존재 이유는 대부분 "직렬화 고정"이다.** mobile-dev 가 지적한 두 가지가 여기서 막힌다:
 *  1. `challengeDate` 가 `[2026,7,28]` 배열로 나가면 모바일 `String` 파싱이 깨진다.
 *  2. `deadline` / `createdAt` 이 `"yyyy-MM-dd HH:mm:ss"` 를 벗어나면(=`T` 구분자나 나노초가 섞이면)
 *     모바일 커스텀 파서가 실패한다 — ADR-0010 이후 관대하게 받아주지 않는다.
 * 그래서 jsonPath 로 **문자열 그대로** assert 한다.
 */
@WebMvcTest(controllers = [ChallengeCommandController::class])
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler::class)
class ChallengeCommandControllerTest {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var objectMapper: ObjectMapper

    @MockitoBean
    lateinit var challengeCommandService: ChallengeCommandService

    /** soul-oath 로 컨트롤러가 상세 조회 서비스도 주입받는다. 슬라이스 컨텍스트 로드에 필요. */
    @MockitoBean
    lateinit var challengeDetailService: ChallengeDetailService

    /** challenge-forfeit 로 기권 서비스도 주입받는다. */
    @MockitoBean
    lateinit var challengeForfeitService: ChallengeForfeitService

    private val meId = 42L

    /** soul-oath 이후 create/accept 가 서명을 받는다. 서버가 저장하는 compact 문자열 형태. */
    private val SIG = """{"v":1,"g":1000,"s":[[100,200,110,210]]}"""
    private val ACCEPT_SIG = """{"v":1,"g":1000,"s":[[10,20,30,40]]}"""

    @BeforeEach
    fun setUpAuthentication() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(
                meId,
                null,
                listOf(SimpleGrantedAuthority("ROLE_USER")),
            )
    }

    // ─── 1. POST /challenges ─────────────────────────────────────

    @Test
    fun `create - 정상 응답 + challengeDate 는 평문 ISO date 문자열이다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동 1시간", "TEXT", "커피 사기", null, "2026-07-28", SIG),
        ).thenReturn(challenge(id = 100L, status = ChallengeStatus.PENDING))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"opponentIds":[7],"myMission":"운동 1시간","betType":"TEXT","betContent":"커피 사기","challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}
                    """.trimIndent(),
                ),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            .andExpect(jsonPath("$.data.challengeId").value(100))
            .andExpect(jsonPath("$.data.status").value("PENDING"))
            // 🔴 배열 `[2026,7,28]` 회귀 방지 — 모바일은 String 으로 받는다.
            .andExpect(jsonPath("$.data.challengeDate").value("2026-07-28"))
            // 🔴 Z suffix 고정 — `+09:00` 이나 나노초가 섞이면 안 된다.
            .andExpect(jsonPath("$.data.deadline").value("2026-07-29 00:00:00"))
    }

    @Test
    fun `create - 친구가 아니면 code 700 + 확정 문구`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "TEXT", "커피", null, "2026-07-28", SIG),
        ).thenThrow(SnackbarException(ChallengeCommandService.MSG_NOT_FRIEND))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("친구에게만 챌린지를 걸 수 있어요"))
    }

    @Test
    fun `create - 미션 101자는 bean validation 이 code 700 으로 막는다`() {
        val tooLong = "가".repeat(101)

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        mapOf(
                            "opponentId" to 7,
                            "myMission" to tooLong,
                            "betType" to "TEXT",
                            "betContent" to "커피",
                            "challengeDate" to "2026-07-28",
                            "signature" to """{"v":1,"g":1000,"s":[[1,2,3,4]]}""",
                        ),
                    ),
                ),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("미션은 1자 이상 100자 이하로 입력해주세요"))
    }

    @Test
    fun `create - opponentIds 에 0 이하가 있으면 code 700`() {
        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[0],"myMission":"운동","betType":"TEXT","betContent":"커피","challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
    }

    @Test
    fun `create - challengeDate 는 문자열 그대로 service 에 전달된다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "TEXT", "커피", null, "2026-07-29", SIG),
        ).thenReturn(
            challenge(
                id = 101L,
                status = ChallengeStatus.PENDING,
                challengeDate = LocalDate.of(2026, 7, 29),
                deadline = LocalDateTime.of(2026, 7, 30, 0, 0),
            ),
        )

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","challengeDate":"2026-07-29","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.challengeDate").value("2026-07-29"))
            .andExpect(jsonPath("$.data.deadline").value("2026-07-30 00:00:00"))
    }

    @Test
    fun `create - challengeDate 누락은 마감을 선택해주세요 700 이다`() {
        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("마감을 선택해주세요"))
        Mockito.verifyNoInteractions(challengeCommandService)
    }

    @Test
    fun `create - 구 앱 요청(구 마감 enum 필드만 실림)은 500 이 아니라 마감을 선택해주세요 700 이다`() {
        // 🔴 challenge-deadline-date D5 — 하위 호환 없음. Jackson 이 모르는 필드를 무시하므로
        //    구 필드는 조용히 버려지고 challengeDate 누락 경로로 떨어진다. 이 문구가 구 빌드 사용자가 보는 것이다.
        //    ⚠️ 아래 본문은 **배포된 구 빌드가 실제로 보내는 바이트**라 구 필드명이 남는다 — grep 기준의 의도된 예외.
        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","deadlineType":"TODAY","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("마감을 선택해주세요"))
        Mockito.verifyNoInteractions(challengeCommandService)
    }

    @Test
    fun `create - 범위 밖 문구가 HTTP 200 + 700 으로 나간다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "TEXT", "커피", null, "2026-02-30", SIG),
        ).thenThrow(SnackbarException(ChallengeCommandService.MSG_DATE_OUT_OF_RANGE))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                // 없는 날짜도 컨트롤러는 손대지 않고 원문 그대로 넘긴다 — 파싱은 service 의 STRICT 가 한다.
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","challengeDate":"2026-02-30","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("오늘부터 3개월 안의 날짜를 골라주세요"))
    }

    @Test
    fun `create - challengeDate 가 배열이면 400 이 아니라 요청 형식 700 이다`() {
        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","challengeDate":[2026,7,28],"signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("요청 형식이 올바르지 않습니다"))
        Mockito.verifyNoInteractions(challengeCommandService)
    }

    // ─── 1-1. point-bet — 내기 3필드 (계약 §2) ─────────────────────

    @Test
    fun `create - POINT 는 betType betContent betPoint 를 원문 그대로 service 에 넘긴다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "POINT", null, 10_000L, "2026-07-28", SIG),
        ).thenReturn(challenge(id = 100L, status = ChallengeStatus.PENDING))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"POINT","betContent":null,"betPoint":10000,"challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.data.challengeId").value(100))
    }

    /** 🔴 키 누락과 명시적 null 은 같다(계약 §2, mobile 제안 F) — 둘 다 service 에 null 로 간다. */
    @Test
    fun `create - 내기 키 누락은 명시적 null 과 같다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "TEXT", "커피", null, "2026-07-28", SIG),
        ).thenReturn(challenge(id = 100L, status = ChallengeStatus.PENDING))

        listOf(
            """{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}""",
            """{"opponentIds":[7],"myMission":"운동","betType":"TEXT","betContent":"커피","betPoint":null,"challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}""",
        ).forEach { body ->
            mockMvc.perform(post("/api/v1/challenges").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.error").value(false))
                .andExpect(jsonPath("$.data.challengeId").value(100))
        }
        Mockito.verify(challengeCommandService, Mockito.times(2))
            .create(meId, listOf(7L), "운동", "TEXT", "커피", null, "2026-07-28", SIG)
    }

    /** POINT 의 빈 문자열은 null 로 바꾸지 않는다 — service 가 조합 불일치(700)로 거부해야 하므로 원문 그대로 넘긴다. */
    @Test
    fun `create - 빈 문자열 betContent 는 null 로 접히지 않고 그대로 넘어간다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "POINT", "", 10L, "2026-07-28", SIG),
        ).thenThrow(SnackbarException(ChallengeCommandService.MSG_BET_MISMATCH))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"POINT","betContent":"","betPoint":10,"challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("내기 내용을 다시 확인해주세요"))
    }

    /**
     * 🔴 `betContent` 에 bean validation(@Size) 이 없다 — betType 이 없는 요청에 길이 문구가 먼저 나가면 계약의 검사 순서
     * (종류 → 조합 → 길이)가 깨진다. 101자 + betType 없음은 service 까지 가서 '내기 종류' 문구가 나와야 한다.
     */
    @Test
    fun `create - betType 없음 + 101자 내기는 길이가 아니라 내기 종류 문구다`() {
        val tooLong = "가".repeat(101)
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", null, tooLong, null, "2026-07-28", SIG),
        ).thenThrow(SnackbarException(ChallengeCommandService.MSG_BET_TYPE_INVALID))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        mapOf(
                            "opponentIds" to listOf(7),
                            "myMission" to "운동",
                            "betContent" to tooLong,
                            "challengeDate" to "2026-07-28",
                            "signature" to SIG,
                        ),
                    ),
                ),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("내기 종류를 선택해주세요"))
    }

    @Test
    fun `create - 잔액 부족은 700 포인트가 부족해요`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "POINT", null, 2_000_000L, "2026-07-28", SIG),
        ).thenThrow(SnackbarException(ChallengeCommandService.MSG_POINT_INSUFFICIENT))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"POINT","betPoint":2000000,"challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("포인트가 부족해요"))
    }

    // ─── P19 — betPoint 필드 전용 엄격 deserializer ──────────────

    /** 🔴 본문 형식 검사 단계라 service 에 도달하지 않는다 — 서비스 검증 순서보다 먼저(계약 §2 에러 표). */
    @Test
    fun `create - P19 정수가 아닌 betPoint 는 700 걸 포인트는 정수로 입력해주세요 이고 service 를 부르지 않는다`() {
        listOf("1.5", "10000.0", "\"10000\"", "true", "9223372036854775808", "[1]", "{}").forEach { bad ->
            mockMvc.perform(
                post("/api/v1/challenges")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"opponentIds":[7],"myMission":"운동","betType":"POINT","betPoint":$bad,"challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
            )
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.error").value(true))
                .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
                .andExpect(jsonPath("$.message").value("걸 포인트는 정수로 입력해주세요"))
        }
        Mockito.verifyNoInteractions(challengeCommandService)
    }

    /** P19 문구는 betPoint 에만 — 다른 본문 형식 오류는 기존 문구 그대로다. */
    @Test
    fun `create - P19 다른 본문 형식 오류는 기존 문구 요청 형식이 올바르지 않습니다 그대로다`() {
        listOf(
            """{"opponentIds":}""",
            """{"opponentIds":"x","myMission":"운동","betType":"POINT","betPoint":10}""",
            """{"opponentIds":[7],"myMission":["운동"],"betType":"POINT","betPoint":10}""",
        ).forEach { body ->
            mockMvc.perform(post("/api/v1/challenges").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
                .andExpect(jsonPath("$.message").value("요청 형식이 올바르지 않습니다"))
        }
        Mockito.verifyNoInteractions(challengeCommandService)
    }

    @Test
    fun `create - P19 정수 betPoint 는 Long 그대로 service 에 넘어간다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L), "운동", "POINT", null, Long.MAX_VALUE, "2026-07-28", SIG),
        ).thenReturn(challenge(id = 100L, status = ChallengeStatus.PENDING))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7],"myMission":"운동","betType":"POINT","betContent":null,"betPoint":9223372036854775807,"challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.data.challengeId").value(100))
    }

    /** G29 — 옛 앱이 rejectRule 을 보내도 알 수 없는 키라 무시되고 200 이다(받는 필드가 없다). */
    @Test
    fun `create - G29 rejectRule CANCEL_ALL 을 보내도 200 이고 무시된다`() {
        Mockito.`when`(
            challengeCommandService.create(meId, listOf(7L, 8L), "운동", "TEXT", "커피", null, "2026-07-28", SIG),
        ).thenReturn(challenge(id = 100L, status = ChallengeStatus.PENDING))

        mockMvc.perform(
            post("/api/v1/challenges")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"opponentIds":[7,8],"myMission":"운동","betType":"TEXT","betContent":"커피","challengeDate":"2026-07-28","signature":"{\"v\":1,\"g\":1000,\"s\":[[100,200,110,210]]}","rejectRule":"CANCEL_ALL"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.data.challengeId").value(100))
        Mockito.verify(challengeCommandService).create(meId, listOf(7L, 8L), "운동", "TEXT", "커피", null, "2026-07-28", SIG)
    }

    @Test
    fun `accept - 잔액 부족은 705 포인트가 부족해요`() {
        Mockito.`when`(challengeCommandService.accept(anyLong(), anyLong(), anyString(), anyString()))
            .thenThrow(OneButtonDialogException(ChallengeCommandService.MSG_POINT_INSUFFICIENT))

        mockMvc.perform(
            post("/api/v1/challenges/7/accept")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("myMission" to "책", "signature" to ACCEPT_SIG))),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("포인트가 부족해요"))
    }

    @Test
    fun `listReceived - POINT 도전장은 betContent null + betPoint number`() {
        Mockito.`when`(challengeCommandService.listReceived(meId)).thenReturn(
            listOf(
                ReceivedChallengeView(
                    challengeId = 8L,
                    challenger = PersonView(userId = 42L, nickname = "민수", profileImageUrl = null),
                    challengerMission = "운동",
                    bet = Bet.Point(10_000L),
                    challengeDate = LocalDate.of(2026, 7, 28),
                    deadline = LocalDateTime.of(2026, 7, 29, 0, 0),
                    createdAt = LocalDateTime.of(2026, 7, 28, 2, 11, 0),
                    participantCount = 2,
                    members = emptyList(),
                ),
            ),
        )

        val raw = mockMvc.perform(get("/api/v1/challenges/received"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.challenges[0].betType").value("POINT"))
            .andExpect(jsonPath("$.data.challenges[0].betPoint").value(10_000))
            .andReturn().response.contentAsString
        assertTrue(raw.contains(""""betContent":null"""), "POINT 의 betContent 는 키째 null. actual=$raw")
        assertTrue(raw.contains(""""betPoint":10000"""), "betPoint 는 JSON number. actual=$raw")
        assertTrue(!raw.contains(""""bet":"""), "옛 bet 키가 없어야 한다. actual=$raw")
    }

    // ─── 2. GET /challenges/received ─────────────────────────────

    @Test
    fun `listReceived - 전 필드 직렬화 + createdAt 초 단위 절삭`() {
        Mockito.`when`(challengeCommandService.listReceived(meId)).thenReturn(
            listOf(
                ReceivedChallengeView(
                    challengeId = 7L,
                    challenger = PersonView(userId = 42L, nickname = "민수", profileImageUrl = "https://cdn/u/42.jpg"),
                    challengerMission = "오늘 운동 1시간 하기",
                    bet = Bet.Text("커피 사기"),
                    challengeDate = LocalDate.of(2026, 7, 28),
                    deadline = LocalDateTime.of(2026, 7, 29, 0, 0),
                    // 나노초가 붙은 값 — 응답에서는 잘려야 한다.
                    createdAt = LocalDateTime.of(2026, 7, 28, 2, 11, 0, 123_456_000),
                    participantCount = 2,
                    members = emptyList(),
                ),
            ),
        )

        mockMvc.perform(get("/api/v1/challenges/received"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            .andExpect(jsonPath("$.data.challenges.length()").value(1))
            .andExpect(jsonPath("$.data.challenges[0].challengeId").value(7))
            .andExpect(jsonPath("$.data.challenges[0].opponent.id").value(42))
            .andExpect(jsonPath("$.data.challenges[0].opponent.nickname").value("민수"))
            .andExpect(jsonPath("$.data.challenges[0].opponent.profileImageUrl").value("https://cdn/u/42.jpg"))
            .andExpect(jsonPath("$.data.challenges[0].opponent.mission").value("오늘 운동 1시간 하기"))
            .andExpect(jsonPath("$.data.challenges[0].betType").value("TEXT"))
            .andExpect(jsonPath("$.data.challenges[0].betContent").value("커피 사기"))
            .andExpect(jsonPath("$.data.challenges[0].betPoint").value(null as Any?))
            .andExpect(jsonPath("$.data.challenges[0].challengeDate").value("2026-07-28"))
            .andExpect(jsonPath("$.data.challenges[0].deadline").value("2026-07-29 00:00:00"))
            // 🔴 `.123456` 이 남으면 안 된다 (api-contract 확정: 초 단위 절삭).
            .andExpect(jsonPath("$.data.challenges[0].createdAt").value("2026-07-28 02:11:00"))
            // group-challenge 계약 §9 — 1:1 은 2명 · 다른 초대자 0. rejectRule 키는 G29 로 삭제됐다.
            .andExpect(jsonPath("$.data.challenges[0].participantCount").value(2))
            .andExpect(jsonPath("$.data.challenges[0].rejectRule").doesNotExist())
            .andExpect(jsonPath("$.data.challenges[0].members").isArray)
            .andExpect(jsonPath("$.data.challenges[0].members.length()").value(0))
    }

    @Test
    fun `listReceived - 프로필 이미지가 없으면 null 로 나간다`() {
        Mockito.`when`(challengeCommandService.listReceived(meId)).thenReturn(
            listOf(
                ReceivedChallengeView(
                    challengeId = 7L,
                    challenger = PersonView(userId = 42L, nickname = "민수", profileImageUrl = null),
                    challengerMission = "운동",
                    bet = Bet.Text("커피"),
                    challengeDate = LocalDate.of(2026, 7, 28),
                    deadline = LocalDateTime.of(2026, 7, 29, 0, 0),
                    createdAt = LocalDateTime.of(2026, 7, 28, 2, 11, 0),
                    participantCount = 2,
                    members = emptyList(),
                ),
            ),
        )

        mockMvc.perform(get("/api/v1/challenges/received"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.challenges[0].opponent.profileImageUrl").doesNotExist())
            // nullable 이 아닌 필드는 계속 존재해야 한다.
            .andExpect(jsonPath("$.data.challenges[0].opponent.nickname").value("민수"))
    }

    @Test
    fun `listReceived - 0건이면 null 이 아니라 빈 배열`() {
        Mockito.`when`(challengeCommandService.listReceived(meId)).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/challenges/received"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.challenges").isArray)
            .andExpect(jsonPath("$.data.challenges.length()").value(0))
    }

    // ─── 3. POST /challenges/{id}/accept ─────────────────────────

    @Test
    fun `accept - IN_PROGRESS 응답`() {
        Mockito.`when`(challengeCommandService.accept(meId, 7L, "책 30페이지 읽기", ACCEPT_SIG))
            .thenReturn(challenge(id = 7L, status = ChallengeStatus.IN_PROGRESS))

        mockMvc.perform(
            post("/api/v1/challenges/7/accept")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"myMission":"책 30페이지 읽기","signature":"{\"v\":1,\"g\":1000,\"s\":[[10,20,30,40]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.data.challengeId").value(7))
            .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"))
    }

    @Test
    fun `accept - 이미 처리된 챌린지는 code 705`() {
        Mockito.`when`(challengeCommandService.accept(anyLong(), anyLong(), anyString(), anyString()))
            .thenThrow(OneButtonDialogException(ChallengeCommandService.MSG_ALREADY_HANDLED))

        mockMvc.perform(
            post("/api/v1/challenges/7/accept")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"myMission":"책","signature":"{\"v\":1,\"g\":1000,\"s\":[[10,20,30,40]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("이미 처리된 챌린지예요"))
    }

    @Test
    fun `accept - 마감 경과는 code 705 + 확정 문구`() {
        Mockito.`when`(challengeCommandService.accept(anyLong(), anyLong(), anyString(), anyString()))
            .thenThrow(OneButtonDialogException(ChallengeCommandService.MSG_EXPIRED))

        mockMvc.perform(
            post("/api/v1/challenges/7/accept")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"myMission":"책","signature":"{\"v\":1,\"g\":1000,\"s\":[[10,20,30,40]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("마감이 지난 챌린지예요"))
    }

    @Test
    fun `accept - 당사자가 아니면 code 700 + 사용자가 이해할 수 있는 문구`() {
        Mockito.`when`(challengeCommandService.accept(anyLong(), anyLong(), anyString(), anyString()))
            .thenThrow(SnackbarException(ChallengeCommandService.MSG_NOT_MY_RECEIVED))

        mockMvc.perform(
            post("/api/v1/challenges/7/accept")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"myMission":"책","signature":"{\"v\":1,\"g\":1000,\"s\":[[10,20,30,40]]}"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            // "권한이 없어요" 는 사용자에게 맥락이 없어 교체된 문구다.
            .andExpect(jsonPath("$.message").value("내가 받은 도전장이 아니에요"))
    }

    // ─── 4. POST /challenges/{id}/reject ─────────────────────────

    @Test
    fun `reject - REJECTED 응답`() {
        Mockito.`when`(challengeCommandService.reject(meId, 7L))
            .thenReturn(challenge(id = 7L, status = ChallengeStatus.REJECTED))

        mockMvc.perform(post("/api/v1/challenges/7/reject"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.data.challengeId").value(7))
            .andExpect(jsonPath("$.data.status").value("REJECTED"))
    }

    @Test
    fun `reject - 존재하지 않는 id 는 code 705`() {
        Mockito.`when`(challengeCommandService.reject(anyLong(), anyLong()))
            .thenThrow(OneButtonDialogException(ChallengeCommandService.MSG_NOT_FOUND))

        mockMvc.perform(post("/api/v1/challenges/999/reject"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("챌린지를 찾을 수 없어요"))
    }

    // ─── 5. DELETE /challenges/{id} ──────────────────────────────

    @Test
    fun `cancel - data challengeId 를 돌려준다`() {
        mockMvc.perform(delete("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            // friends 의 CancelFriendRequestResponse 와 같은 모양 (프로젝트 일관성).
            .andExpect(jsonPath("$.data.challengeId").value(7))
    }

    @Test
    fun `cancel - 챌린저가 아니면 code 700 + 보낸 도전장 문구`() {
        Mockito.doThrow(SnackbarException(ChallengeCommandService.MSG_NOT_MY_SENT))
            .`when`(challengeCommandService).cancel(anyLong(), anyLong())

        mockMvc.perform(delete("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("내가 보낸 도전장이 아니에요"))
    }

    @Test
    fun `cancel - 이미 수락된 챌린지는 code 705`() {
        Mockito.doThrow(OneButtonDialogException(ChallengeCommandService.MSG_ALREADY_HANDLED))
            .`when`(challengeCommandService).cancel(anyLong(), anyLong())

        mockMvc.perform(delete("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("이미 처리된 챌린지예요"))
    }

    // ─── 6. POST /challenges/{id}/forfeit (challenge-forfeit) ────

    /**
     * 🔴 응답 5필드 + **시간 표기**를 문자열 그대로 고정한다 (ADR-0010).
     *
     * 판정 시각은 `Clock` 에서 나노초가 붙어 오므로 컨트롤러가 초 단위로 절삭한다. 그 절삭이
     * 빠지면 `"2026-09-05T14:23:11.123456"` 이 나가고 **모바일 커스텀 파서가 실패한다** —
     * 관대하게 받아주지 않는 것이 양쪽 합의다.
     */
    @Test
    fun `forfeit - 즉시 COMPLETED 응답 + completedAt 은 초 단위 평문이다`() {
        Mockito.`when`(challengeForfeitService.forfeit(meId, 7L)).thenReturn(
            ForfeitView(
                challengeId = 7L,
                status = ChallengeStatus.COMPLETED,
                myResult = Outcome.LOSE,
                // 나노초를 일부러 붙인다 — 컨트롤러가 잘라내는지 보려는 것이다.
                completedAt = LocalDateTime.of(2026, 9, 5, 14, 23, 11, 123_456_789),
            ),
        )

        mockMvc.perform(post("/api/v1/challenges/7/forfeit"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(false))
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            .andExpect(jsonPath("$.data.challengeId").value(7))
            .andExpect(jsonPath("$.data.status").value("COMPLETED"))
            // 🔴 역할 기준 result 는 삭제됐다 (group-challenge 계약 §7).
            .andExpect(jsonPath("$.data.result").doesNotExist())
            .andExpect(jsonPath("$.data.myResult").value("LOSE"))
            .andExpect(jsonPath("$.data.completedAt").value("2026-09-05 14:23:11"))
    }

    /**
     * 진행 중 그룹에서 기권하면(남은 사람 2명 이상) 챌린지가 계속된다 — `status = IN_PROGRESS`, `completedAt` 은
     * **키가 남은 채 null** 이다 (group-challenge 계약 §7, G4). 이 테스트가 옛 *"opponent 가 기권하면 result 가
     * CHALLENGER_WIN"* 을 대체한다 — 역할 기준 result 가 사라져 뒤집을 대상이 없다.
     */
    @Test
    fun `forfeit - 진행 중 그룹 기권은 IN_PROGRESS 이고 completedAt 은 키 존재 + null 이다`() {
        Mockito.`when`(challengeForfeitService.forfeit(meId, 7L)).thenReturn(
            ForfeitView(
                challengeId = 7L,
                status = ChallengeStatus.IN_PROGRESS,
                myResult = Outcome.LOSE,
                completedAt = null,
            ),
        )

        val body = mockMvc.perform(post("/api/v1/challenges/7/forfeit"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.data.myResult").value("LOSE"))
            .andReturn().response.contentAsString
        assertTrue(body.contains(""""completedAt":null"""), "actual=$body")
    }

    /**
     * 🔴 **거부 코드가 705 다** — 계약 초안(700)에서 바꾼 지점이라 wire 로 잠근다 (계약 §4 협의 이력).
     *
     * 근거: 같은 문장(`"챌린지를 찾을 수 없어요"`)이 상세·취소·인증에서 이미 705 로 나간다.
     * 기권만 700 이면 **같은 사실이 화면마다 다른 UI 로** 뜬다.
     */
    @Test
    fun `forfeit - 없는 챌린지는 code 705`() {
        Mockito.`when`(challengeForfeitService.forfeit(anyLong(), anyLong()))
            .thenThrow(OneButtonDialogException(ChallengeForfeitService.MSG_NOT_FOUND))

        mockMvc.perform(post("/api/v1/challenges/999/forfeit"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("챌린지를 찾을 수 없어요"))
    }

    @Test
    fun `forfeit - 진행 중이 아니면 code 705`() {
        Mockito.`when`(challengeForfeitService.forfeit(anyLong(), anyLong()))
            .thenThrow(OneButtonDialogException(ChallengeForfeitService.MSG_NOT_IN_PROGRESS))

        mockMvc.perform(post("/api/v1/challenges/7/forfeit"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("진행 중인 챌린지만 기권할 수 있어요"))
    }

    /**
     * 🔴 이미 인증한 사람의 기권도 **705** 다. 인증은 무를 수 없으므로 사용자가 고칠 것이
     * 없고, 이 응답이 나갔다는 건 **기권 진입점이 남아 있는 낡은 화면**이라는 뜻이다.
     * (spec §3 은 이 항목을 `code=700` 으로 적었다 — 계약 §4 협의 이력에서 개정.)
     */
    @Test
    fun `forfeit - 이미 인증했으면 code 705`() {
        Mockito.`when`(challengeForfeitService.forfeit(anyLong(), anyLong()))
            .thenThrow(OneButtonDialogException(ChallengeForfeitService.MSG_ALREADY_VERIFIED))

        mockMvc.perform(post("/api/v1/challenges/7/forfeit"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("이미 인증해서 기권할 수 없어요"))
    }

    /** 당사자가 아닌 것은 **권한** 문제라 700 이다 — 위 세 건과 축이 다르다. */
    @Test
    fun `forfeit - 당사자가 아니면 code 700`() {
        Mockito.`when`(challengeForfeitService.forfeit(anyLong(), anyLong()))
            .thenThrow(SnackbarException(ChallengeForfeitService.MSG_NOT_MINE))

        mockMvc.perform(post("/api/v1/challenges/7/forfeit"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("내 챌린지가 아니에요"))
    }

    // ─── 7. GET /challenges/bet-eligibility (notification-landing N7 §1) ──

    private fun eligibility(betPoint: Long, vararg items: Pair<Long, Boolean>) = BetEligibilityView(
        betPoint = betPoint,
        items = items.map { (id, can) -> BetEligibilityItemView(id, can) },
    )

    @Test
    fun `betEligibility - userIds 쉼표형과 반복형이 같은 목록으로 service 에 가고 같은 응답이다`() {
        Mockito.`when`(challengeCommandService.betEligibility(meId, 10_000L, listOf(12L, 15L)))
            .thenReturn(eligibility(10_000L, 12L to true, 15L to false))

        val comma = mockMvc.perform(get("/api/v1/challenges/bet-eligibility?betPoint=10000&userIds=12,15"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            .andExpect(jsonPath("$.data.betPoint").value(10_000))
            .andExpect(jsonPath("$.data.items[0].userId").value(12))
            .andExpect(jsonPath("$.data.items[0].canBet").value(true))
            .andExpect(jsonPath("$.data.items[1].userId").value(15))
            .andExpect(jsonPath("$.data.items[1].canBet").value(false))
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        val repeated = mockMvc.perform(get("/api/v1/challenges/bet-eligibility?betPoint=10000&userIds=12&userIds=15"))
            .andExpect(status().isOk)
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        // 쉼표 뒤 공백도 같다(원소마다 쉼표로 다시 나눈 뒤 trim).
        val mixed = mockMvc.perform(get("/api/v1/challenges/bet-eligibility").param("betPoint", "10000").param("userIds", "12, 15"))
            .andExpect(status().isOk)
            .andReturn().response.getContentAsString(Charsets.UTF_8)

        assertEquals(objectMapper.readTree(comma), objectMapper.readTree(repeated))
        assertEquals(objectMapper.readTree(comma), objectMapper.readTree(mixed))
    }

    @Test
    fun `betEligibility - 응답 data 키는 betPoint·items·nonFriendPairs, 항목 키는 userId·canBet 뿐 (잔액 숫자 없음)`() {
        Mockito.`when`(challengeCommandService.betEligibility(meId, 1L, listOf(3L)))
            .thenReturn(eligibility(1L, 3L to true))

        val root = objectMapper.readTree(
            mockMvc.perform(get("/api/v1/challenges/bet-eligibility").param("betPoint", "1").param("userIds", "3"))
                .andReturn().response.getContentAsString(Charsets.UTF_8),
        )
        assertEquals(setOf("error", "code", "message", "data"), root.fieldNames().asSequence().toSet())
        // point-ledger §7 — nonFriendPairs 키 추가(additive, 없으면 []). 잔액 숫자는 여전히 없다.
        assertEquals(setOf("betPoint", "items", "nonFriendPairs"), root.path("data").fieldNames().asSequence().toSet())
        assertTrue(root.path("data").path("nonFriendPairs").isArray && root.path("data").path("nonFriendPairs").isEmpty)
        assertEquals(setOf("userId", "canBet"), root.path("data").path("items").first().fieldNames().asSequence().toSet())
    }

    /** 숫자 아닌 userIds 는 null 로 넘겨 service 가 계약 문구(700)를 낸다 — 타입 변환 예외(500/400)가 아니다. */
    @Test
    fun `betEligibility - userIds 없음·빈 값·숫자 아님은 null 로 넘어가 700 이다`() {
        Mockito.`when`(challengeCommandService.betEligibility(meId, 10_000L, null))
            .thenThrow(SnackbarException(ChallengeCommandService.MSG_OPPONENTS_EMPTY))

        listOf("", "&userIds=", "&userIds=abc", "&userIds=12,abc", "&userIds=12&userIds=x", "&userIds=12,,15", "&userIds=1.5").forEach { q ->
            mockMvc.perform(get("/api/v1/challenges/bet-eligibility?betPoint=10000$q"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.error").value(true))
                .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
                .andExpect(jsonPath("$.message").value("함께할 친구를 골라주세요"))
        }
    }

    @Test
    fun `betEligibility - betPoint 없음·정수 아님은 null 로 넘어가 700 이다`() {
        Mockito.`when`(challengeCommandService.betEligibility(meId, null, listOf(12L)))
            .thenThrow(SnackbarException(ChallengeCommandService.MSG_BET_POINT_INVALID))

        listOf("", "betPoint=&", "betPoint=abc&", "betPoint=1.5&", "betPoint=10000.0&", "betPoint=9223372036854775808&").forEach { q ->
            mockMvc.perform(get("/api/v1/challenges/bet-eligibility?${q}userIds=12"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
                .andExpect(jsonPath("$.message").value("걸 포인트를 1 이상 입력해주세요"))
        }
    }

    @Test
    fun `betEligibility - 친구 아님 700 은 data 없이 나간다`() {
        Mockito.`when`(challengeCommandService.betEligibility(meId, 10_000L, listOf(12L)))
            .thenThrow(SnackbarException(ChallengeCommandService.MSG_NOT_FRIEND))

        val root = objectMapper.readTree(
            mockMvc.perform(get("/api/v1/challenges/bet-eligibility?betPoint=10000&userIds=12"))
                .andExpect(status().isOk)
                .andReturn().response.getContentAsString(Charsets.UTF_8),
        )
        assertEquals(ResponseCode.SNACKBAR_ERROR, root.path("code").asInt())
        assertEquals("친구에게만 챌린지를 걸 수 있어요", root.path("message").asText())
        assertTrue(!root.has("data"), "canBet 이 하나도 나가지 않는다")
    }

    // ─── fixtures ────────────────────────────────────────────────

    private fun challenge(
        id: Long,
        status: ChallengeStatus,
        challengeDate: LocalDate = LocalDate.of(2026, 7, 28),
        deadline: LocalDateTime = LocalDateTime.of(2026, 7, 29, 0, 0),
    ) = oneOnOne(
        id = id,
        challengerId = meId,
        opponentId = 7L,
        challengerMission = "운동 1시간",
        opponentMission = if (status == ChallengeStatus.IN_PROGRESS) "책 30페이지" else null,
        betContent = "커피 사기",
        challengeDate = challengeDate,
        deadline = deadline,
        status = status,
        result = null,
        createdAt = LocalDateTime.of(2026, 7, 28, 2, 11, 0),
        completedAt = null,
        forfeitedBy = null,
    )
}
