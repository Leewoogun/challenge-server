package com.lwg.challenge.controller.challenge

import com.lwg.challenge.controller.common.exception.GlobalExceptionHandler
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.verification.VerificationStatus
import com.lwg.challenge.service.verification.PartyVerificationView
import com.lwg.challenge.domain.common.ResponseCode
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.service.challenge.ChallengeCommandService
import com.lwg.challenge.service.challenge.ChallengeDetailService
import com.lwg.challenge.service.challenge.ChallengeForfeitService
import com.lwg.challenge.service.challenge.ChallengeDetailView
import com.lwg.challenge.service.challenge.ContractView
import com.lwg.challenge.service.challenge.ParticipantView
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDateTime

/**
 * `GET /api/v1/challenges/{id}` 슬라이스 테스트 (soul-oath #24).
 *
 * ## 왜 뒤늦게 생겼나 — 이 엔드포인트는 테스트가 **0건**이었다
 *
 * `ChallengeDetailService` 는 `ChallengeCommandControllerTest` 에 `@MockitoBean` 으로 **주입만**
 * 돼 있었다(슬라이스 컨텍스트 로드용). 즉 **서버는 자기가 `contract: null` 을 내보낸다는 걸
 * 한 번도 확인한 적이 없다.** 실사용에서 모바일 상세 화면이 깨지고 나서야 드러났다.
 *
 * ## 🔴 이 테스트의 핵심은 "키가 없는 것"과 "키가 null 인 것"의 구분이다
 *
 * 모바일 kotlinx.serialization 기준으로 둘은 **다른 실패**를 낸다:
 * ```
 * 키 자체가 없음        → MissingFieldException  (기본값이 없으면)
 * 키가 있고 값이 null   → JsonConvertException   (필드가 non-nullable 이면)
 * ```
 * 그래서 `jsonPath(...).doesNotExist()` / `.value(null)` 로만 보면 **둘을 구별하지 못한다.**
 * 아래 null 케이스들은 **원문 문자열에 `"contract":null` 이 실제로 들어 있는지**까지 확인한다.
 *
 * 이게 회귀 방지로 중요한 이유: 누군가 `@JsonInclude(NON_NULL)` 을 켜면 **응답에서 키가 사라지고**
 * 모바일 실패 모드가 조용히 바뀐다. 서버 테스트는 전부 통과한 채로.
 */
@WebMvcTest(controllers = [ChallengeCommandController::class])
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler::class)
class ChallengeDetailControllerTest {

    @Autowired
    lateinit var mockMvc: MockMvc

    @MockitoBean
    lateinit var challengeDetailService: ChallengeDetailService

    /** 같은 컨트롤러가 주입받으므로 슬라이스 컨텍스트 로드에 필요. */
    @MockitoBean
    lateinit var challengeCommandService: ChallengeCommandService

    /** challenge-forfeit 로 같은 컨트롤러가 하나 더 주입받는다. 컨텍스트 로드용. */
    @MockitoBean
    lateinit var challengeForfeitService: ChallengeForfeitService

    private val meId = 42L

    @BeforeEach
    fun setUpAuthentication() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(
                meId,
                null,
                listOf(SimpleGrantedAuthority("ROLE_USER")),
            )
    }

    // ─── 1. 정상 (모든 필드 채워짐) ───────────────────────────────

    @Test
    fun `참가자 목록을 서비스가 정한 순서 그대로 반환한다`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(fullView())

        mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            .andExpect(jsonPath("$.data.challengeId").value(7))
            .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"))
            // G29 — rejectRule 키 삭제. TEXT 판이라 정산 문장은 키 존재 + null (P15).
            .andExpect(jsonPath("$.data.rejectRule").doesNotExist())
            .andExpect(jsonPath("$.data.settlementSentence").value(null as Any?))
            .andExpect(jsonPath("$.data.canStartNow").value(false))
            // 나 → 신청자 → 초대 순 (계약 §0.4). 컨트롤러는 순서를 바꾸지 않는다.
            .andExpect(jsonPath("$.data.participants[0].userId").value(1))
            .andExpect(jsonPath("$.data.participants[0].isMe").value(true))
            .andExpect(jsonPath("$.data.participants[1].userId").value(14))
            .andExpect(jsonPath("$.data.participants[1].isChallenger").value(true))
            .andExpect(jsonPath("$.data.participants[1].response").value("SIGNED"))
            // 🔴 삭제된 옛 키가 나가지 않는다 (group-challenge 계약 §2).
            .andExpect(jsonPath("$.data.me").doesNotExist())
            .andExpect(jsonPath("$.data.opponent").doesNotExist())
            .andExpect(jsonPath("$.data.challenger").doesNotExist())
            // ADR-0010 wire 포맷
            .andExpect(jsonPath("$.data.deadline").value("2026-08-04 00:00:00"))
            .andExpect(jsonPath("$.data.challengeDate").value("2026-08-03"))
            .andExpect(jsonPath("$.data.participants[0].signedAt").value("2026-08-03 11:20:00"))
            .andExpect(jsonPath("$.data.participants[1].signedAt").value("2026-08-03 11:25:00"))
    }

    @Test
    fun `서명은 문자열로 나간다 - 객체가 아니다`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(fullView())

        val body = mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andReturn().response.getContentAsString(Charsets.UTF_8)

        // 🔴 @JsonRawValue 가 다시 붙으면 **객체**로 나가고, 모바일이 JsonElement 재인코딩을 타
        //    §4.2 무손실이 깨진다. 이스케이프된 문자열인지 원문으로 확인한다.
        assertTrue(
            body.contains("\"signature\":\"{\\\"v\\\":1"),
            "서명이 이스케이프된 JSON 문자열이어야 한다(객체 아님). actual=$body",
        )
        assertTrue(
            !body.contains("\"signature\":{"),
            "서명이 객체로 나가고 있다 — @JsonRawValue 가 붙었는지 확인해라. actual=$body",
        )
    }

    // ─── 2. 🔴 contract: null (레거시 — #24) ─────────────────────

    @Test
    fun `계약서가 없으면 contract 는 키가 존재하고 값이 null 이다`() {
        // soul-oath 배포 이전에 만들어진 챌린지(실 DB id=11). 백필로 없앨 수 없다 — 서명을 만들면 없던 맹세를
        // 날조하는 것이고, 미서명으로 채우면 "is_finalized=true 인 시점에만 IN_PROGRESS" 불변식을 깬다.
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong()))
            .thenReturn(fullView().copy(contract = null))

        val body = mockMvc.perform(get("/api/v1/challenges/11"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.code").value(ResponseCode.SUCCESS))
            // 나머지 필드는 정상이어야 한다 — 화면 전체가 깨지면 안 된다.
            .andExpect(jsonPath("$.data.challengeId").value(7))
            .andExpect(jsonPath("$.data.participants[0].nickname").value("이우건"))
            .andReturn().response.getContentAsString(Charsets.UTF_8)

        assertTrue(
            body.contains(""""contract":null"""),
            "키가 빠지면 모바일 실패 모드가 MissingFieldException 으로 바뀐다. actual=$body",
        )
    }

    @Test
    fun `아직 응답하지 않은 참가자는 미션 서명 결과 인증이 키 존재 + null 이다`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(
            fullView().copy(
                status = ChallengeStatus.PENDING,
                participants = listOf(fullView().participants[0], waiting(id = 15L)),
            ),
        )

        val body = mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.participants[1].response").value("WAITING"))
            .andReturn().response.getContentAsString(Charsets.UTF_8)

        for (key in listOf("mission", "signature", "signedAt", "outcome", "verification")) {
            assertTrue(body.contains(""""$key":null"""), "$key 가 null 로 나가야 한다. actual=$body")
        }
    }

    // ─── 3. 🔴 null 최대 — 모바일 픽스처 원본 ─────────────────────

    @Test
    fun `모든 nullable 이 동시에 null 인 응답도 정상 직렬화된다`() {
        // 실서버로는 만들 수 없는 조합이다. 계약이 허용하는 최대 null 조합을 합성해 mobile 픽스처의 원본으로 넘긴다.
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(
            fullView().copy(
                participants = listOf(
                    fullView().participants[0].copy(profileImageUrl = null, outcome = null, verification = null),
                    waiting(id = 15L),
                ),
                contract = null,
            ),
        )

        val body = mockMvc.perform(get("/api/v1/challenges/11"))
            .andExpect(status().isOk)
            .andReturn().response.getContentAsString(Charsets.UTF_8)

        for (key in listOf("profileImageUrl", "mission", "signature", "signedAt", "outcome", "verification", "contract")) {
            assertTrue(body.contains(""""$key":null"""), "$key 가 null 로 나가야 한다. actual=$body")
        }
        // non-nullable 은 여전히 값이 있어야 한다 — null 조합이라고 전부 비면 안 된다.
        assertTrue(body.contains(""""betContent":"커피 사기""""), "actual=$body")
    }

    // ─── 3.5 판정 결과 · 기권 (참가자별 — group-challenge) ──────────

    /**
     * 결과는 **참가자마다** `outcome` 으로 나간다. 판정 전에는 키가 남은 채 null 이다.
     * 역할 기준 `result` 도, 상위 `myResult` 도 나가지 않는다(같은 사실의 두 번째 출처).
     */
    @Test
    fun `판정되면 참가자 outcome 이 나가고 그 전에는 키 존재 + null 이다`() {
        val judged = fullView().copy(
            status = ChallengeStatus.COMPLETED,
            participants = listOf(
                fullView().participants[0].copy(outcome = Outcome.WIN),
                fullView().participants[1].copy(outcome = Outcome.LOSE, forfeited = true),
            ),
        )
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(judged)

        mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("COMPLETED"))
            .andExpect(jsonPath("$.data.participants[0].outcome").value("WIN"))
            .andExpect(jsonPath("$.data.participants[1].outcome").value("LOSE"))
            // 기권은 참가자 칸이다 — 앱은 userId 비교 없이 "누가 기권했나" 를 그린다.
            .andExpect(jsonPath("$.data.participants[1].forfeited").value(true))
            .andExpect(jsonPath("$.data.result").doesNotExist())
            .andExpect(jsonPath("$.data.myResult").doesNotExist())
            .andExpect(jsonPath("$.data.forfeitedBy").doesNotExist())

        // 판정 전 — 키는 남고 값만 null 이다 (#24 와 같은 축).
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(fullView())

        val body = mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andReturn().response.getContentAsString(Charsets.UTF_8)

        assertTrue(
            body.contains(""""outcome":null"""),
            "키가 빠지면 모바일 실패 모드가 MissingFieldException 으로 바뀐다. actual=$body",
        )
    }

    // ─── 3.7 인증 (인증 현황 API 에서 옮겨 옴 — group-challenge 계약 §6) ──

    /** VERIFIED 인 쪽만 **만료 없는 상대 경로**를 갖는다 — 앱이 자기 baseUrl 에 붙인다. */
    @Test
    fun `VERIFIED 인 참가자만 사진 경로를 갖는다`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(fullView())

        mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.participants[0].verification.status").value("VERIFIED"))
            .andExpect(jsonPath("$.data.participants[0].verification.photoUrl").value("/api/v1/challenges/7/photos/1"))
            .andExpect(jsonPath("$.data.participants[0].verification.verifiedAt").value("2026-08-14 15:32:10"))
            .andExpect(jsonPath("$.data.participants[1].verification.status").value("PENDING"))
            // userId 는 참가자 칸에 이미 있다 — 인증 칸에 중복하지 않는다.
            .andExpect(jsonPath("$.data.participants[0].verification.userId").doesNotExist())
    }

    /** 🔴 아직 인증 안 한 쪽의 두 필드는 **키가 남은 채 null** 이어야 한다 (#24 선례 — 원문 확인). */
    @Test
    fun `PENDING 인 쪽도 photoUrl 키가 null 로 남는다`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(fullView())

        val body = mockMvc.perform(get("/api/v1/challenges/7"))
            .andReturn().response.contentAsString

        assertTrue(body.contains(""""photoUrl":null"""), "actual=$body")
        assertTrue(body.contains(""""verifiedAt":null"""), "actual=$body")
        // 사진이 없는 것과 **탈퇴로 지워진 것**은 다르다 — 아직 안 올린 쪽은 false 다.
        assertTrue(body.contains(""""photoDeleted":false"""), "actual=$body")
    }

    /**
     * 🔴 탈퇴로 지워진 사진은 `photoUrl = null` 인 채 `photoDeleted = true` 로 나간다 (mypage T-B1 부록 A).
     * 영구 상태를 일시적 실패의 어휘(`"사진을 불러오지 못했어요"`)로 말하지 않게 두 상태가 wire 에서 갈린다.
     */
    @Test
    fun `탈퇴로 지워진 사진은 photoDeleted true 로 나간다`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong())).thenReturn(
            fullView().copy(
                participants = listOf(
                    fullView().participants[0].copy(
                        verification = verified().copy(photoUrl = null, photoDeleted = true),
                    ),
                    fullView().participants[1],
                ),
            ),
        )

        val body = mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            // 탈퇴는 row 를 보존한다 — status 와 verifiedAt 은 그대로다 (mypage T-B2).
            .andExpect(jsonPath("$.data.participants[0].verification.status").value("VERIFIED"))
            .andExpect(jsonPath("$.data.participants[0].verification.verifiedAt").value("2026-08-14 15:32:10"))
            .andExpect(jsonPath("$.data.participants[0].verification.photoDeleted").value(true))
            .andExpect(jsonPath("$.data.participants[1].verification.photoDeleted").value(false))
            .andReturn().response.contentAsString

        assertTrue(body.contains(""""photoUrl":null"""), "actual=$body")
    }

    // ─── 4. 에러 ─────────────────────────────────────────────────

    /** 🔴 spec 수용 기준: 제3자 요청은 거부되고 **사진 경로가 응답에 없다** (인증 현황 API 의 제3자 테스트를 이어받는다). */
    @Test
    fun `당사자가 아니면 code 700 + 확정 문구이고 사진 경로가 없다`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong()))
            .thenThrow(SnackbarException(ChallengeDetailService.MSG_NOT_MINE))

        val body = mockMvc.perform(get("/api/v1/challenges/7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.SNACKBAR_ERROR))
            .andExpect(jsonPath("$.message").value("내 챌린지가 아니에요"))
            .andReturn().response.contentAsString

        assertTrue(!body.contains("/photos/"), "거부 응답에 사진 경로가 새면 안 된다: $body")
    }

    @Test
    fun `없는 id 는 code 705 + 확정 문구`() {
        Mockito.`when`(challengeDetailService.getDetail(anyLong(), anyLong()))
            .thenThrow(OneButtonDialogException(ChallengeDetailService.MSG_NOT_FOUND))

        mockMvc.perform(get("/api/v1/challenges/9999"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.error").value(true))
            .andExpect(jsonPath("$.code").value(ResponseCode.ONE_BUTTON_DIALOG_ERROR))
            .andExpect(jsonPath("$.message").value("챌린지를 찾을 수 없어요"))
    }

    // ─── fixtures ────────────────────────────────────────────────

    private fun verified() = PartyVerificationView(
        status = VerificationStatus.VERIFIED,
        photoUrl = "/api/v1/challenges/7/photos/1",
        verifiedAt = LocalDateTime.of(2026, 8, 14, 15, 32, 10),
        photoDeleted = false,
        aiReason = null,
    )

    private fun waiting(id: Long) = ParticipantView(
        userId = id,
        nickname = "지연",
        profileImageUrl = null,
        isMe = false,
        isChallenger = false,
        response = ParticipantResponse.WAITING,
        mission = null,
        signature = null,
        signedAt = null,
        forfeited = false,
        outcome = null,
        verification = null,
        payout = null,
    )

    private fun fullView() = ChallengeDetailView(
        challengeId = 7L,
        status = ChallengeStatus.IN_PROGRESS,
        challengeDate = "2026-08-03",
        deadline = LocalDateTime.of(2026, 8, 4, 0, 0, 0),
        bet = Bet.Text("커피 사기"),
        pot = null,
        ruleSentence = null,
        settlementSentence = null,
        canStartNow = false,
        participants = listOf(
            ParticipantView(
                userId = 1L,
                nickname = "이우건",
                profileImageUrl = "https://example.com/a.png",
                isMe = true,
                isChallenger = false,
                response = ParticipantResponse.SIGNED,
                mission = "운동 1시간",
                signature = """{"v":1,"g":1000,"s":[[123,456,130,460]]}""",
                signedAt = LocalDateTime.of(2026, 8, 3, 11, 20, 0),
                forfeited = false,
                // IN_PROGRESS 라 null 이다.
                outcome = null,
                verification = verified(),
                payout = null,
            ),
            ParticipantView(
                userId = 14L,
                nickname = "테스터1",
                profileImageUrl = "https://example.com/b.png",
                isMe = false,
                isChallenger = true,
                response = ParticipantResponse.SIGNED,
                mission = "책 30페이지",
                signature = """{"v":1,"g":1000,"s":[[700,200,705,210]]}""",
                signedAt = LocalDateTime.of(2026, 8, 3, 11, 25, 0),
                forfeited = false,
                outcome = null,
                verification = PartyVerificationView(
                    status = VerificationStatus.PENDING,
                    photoUrl = null,
                    verifiedAt = null,
                    photoDeleted = false,
                    aiReason = null,
                ),
                payout = null,
            ),
        ),
        contract = ContractView(content = "영혼의 맹세\n\n...", isFinalized = true),
    )
}
