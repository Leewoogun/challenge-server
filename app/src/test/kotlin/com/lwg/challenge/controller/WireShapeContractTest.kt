package com.lwg.challenge.controller

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lwg.challenge.controller.auth.dto.LoginData
import com.lwg.challenge.controller.auth.dto.LoginResponse
import com.lwg.challenge.controller.auth.dto.RefreshData
import com.lwg.challenge.controller.auth.dto.RefreshResponse
import com.lwg.challenge.controller.challenge.dto.ActiveChallengeDto
import com.lwg.challenge.controller.challenge.dto.ActiveChallengeListData
import com.lwg.challenge.controller.challenge.dto.ActiveChallengeMeDto
import com.lwg.challenge.controller.challenge.dto.ActiveChallengeOtherDto
import com.lwg.challenge.controller.challenge.dto.ActiveChallengeResponse
import com.lwg.challenge.controller.challenge.dto.BetEligibilityData
import com.lwg.challenge.controller.challenge.dto.BetEligibilityItem
import com.lwg.challenge.controller.challenge.dto.BetEligibilityResponse
import com.lwg.challenge.controller.challenge.dto.NonFriendPair
import com.lwg.challenge.controller.challenge.dto.CancelChallengeData
import com.lwg.challenge.controller.challenge.dto.CancelChallengeResponse
import com.lwg.challenge.controller.challenge.dto.ChallengeCreateData
import com.lwg.challenge.controller.challenge.dto.ChallengeCreateResponse
import com.lwg.challenge.controller.challenge.dto.ChallengeDetailData
import com.lwg.challenge.controller.challenge.dto.ChallengeDetailResponse
import com.lwg.challenge.controller.challenge.dto.ChallengeHistoryDto
import com.lwg.challenge.controller.challenge.dto.ChallengeHistoryOtherDto
import com.lwg.challenge.controller.challenge.dto.ChallengeHistoryMonthData
import com.lwg.challenge.controller.challenge.dto.ChallengeHistoryResponse
import com.lwg.challenge.controller.challenge.dto.ChallengeStatusData
import com.lwg.challenge.controller.challenge.dto.ContractDto
import com.lwg.challenge.controller.challenge.dto.ForfeitChallengeData
import com.lwg.challenge.controller.challenge.dto.ForfeitChallengeResponse
import com.lwg.challenge.controller.challenge.dto.MemberDto
import com.lwg.challenge.controller.challenge.dto.ParticipantDto
import com.lwg.challenge.controller.challenge.dto.StartChallengeResponse
import com.lwg.challenge.controller.challenge.dto.WaitingChallengeItem
import com.lwg.challenge.controller.challenge.dto.WaitingChallengesData
import com.lwg.challenge.controller.challenge.dto.WaitingChallengesResponse
import com.lwg.challenge.controller.challenge.dto.PartyVerificationDto
import com.lwg.challenge.controller.challenge.dto.SubmitVerificationData
import com.lwg.challenge.controller.challenge.dto.SubmitVerificationResponse
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengeItem
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengeOpponentDto
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengesData
import com.lwg.challenge.controller.challenge.dto.ReceivedChallengesResponse
import com.lwg.challenge.controller.common.BaseResponse
import com.lwg.challenge.controller.config.JacksonDateTimeConfig
import com.lwg.challenge.controller.friend.dto.AcceptFriendRequestData
import com.lwg.challenge.controller.friend.dto.AcceptFriendRequestResponse
import com.lwg.challenge.controller.friend.dto.FriendChallengeDto
import com.lwg.challenge.controller.friend.dto.FriendChallengesData
import com.lwg.challenge.controller.friend.dto.FriendChallengesResponse
import com.lwg.challenge.controller.friend.dto.FriendItem
import com.lwg.challenge.controller.friend.dto.FriendOngoingDto
import com.lwg.challenge.controller.friend.dto.FriendProfileDto
import com.lwg.challenge.controller.friend.dto.FriendRecordData
import com.lwg.challenge.controller.friend.dto.FriendRecordResponse
import com.lwg.challenge.controller.friend.dto.FriendScoreDto
import com.lwg.challenge.controller.friend.dto.FriendsData
import com.lwg.challenge.controller.friend.dto.FriendsResponse
import com.lwg.challenge.controller.friend.dto.FromUser
import com.lwg.challenge.controller.friend.dto.ReceivedFriendRequestItem
import com.lwg.challenge.controller.friend.dto.ReceivedFriendRequestsData
import com.lwg.challenge.controller.friend.dto.ReceivedFriendRequestsResponse
import com.lwg.challenge.controller.friend.dto.SendFriendRequestData
import com.lwg.challenge.controller.friend.dto.SendFriendRequestResponse
import com.lwg.challenge.controller.friend.dto.UserSearchData
import com.lwg.challenge.controller.friend.dto.UserSearchItem
import com.lwg.challenge.controller.friend.dto.UserSearchResponse
import com.lwg.challenge.controller.ranking.dto.LoserRankingData
import com.lwg.challenge.controller.ranking.dto.LoserRankingItem
import com.lwg.challenge.controller.ranking.dto.LoserRankingResponse
import com.lwg.challenge.controller.record.dto.RecordData
import com.lwg.challenge.controller.record.dto.RecordResponse
import com.lwg.challenge.controller.user.dto.UserInfoData
import com.lwg.challenge.controller.user.dto.UserInfoResponse
import com.lwg.challenge.domain.challenge.BetType
import com.lwg.challenge.domain.challenge.ParticipantResponse
import com.lwg.challenge.domain.challenge.ChallengeStatus
import com.lwg.challenge.domain.challenge.Outcome
import com.lwg.challenge.domain.friend.FriendshipStatus
import com.lwg.challenge.domain.friend.Relation
import com.lwg.challenge.domain.verification.VerificationStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.json.JsonTest
import org.springframework.context.annotation.Import
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/**
 * 응답 wire shape 회귀 방지 — **필드가 사라지거나 이름이 바뀌면 실패한다** (#25 발견 D).
 *
 * ## 왜 필요한가 — nullable 대조가 못 덮는 축이다
 *
 * `#25` 감사에서 실패 모드가 둘로 갈렸다:
 *
 * | 상황 | 결과 |
 * |---|---|
 * | 서버가 명시적 `null` → 모바일 non-nullable 필드 | **터진다** (soul-oath 2건이 이 경우) |
 * | 서버가 **필드를 제거·개명** | 모바일 기본값으로 **조용히 렌더** |
 *
 * 서버 Jackson 에 `@JsonInclude(NON_NULL)` 설정이 없어 **항상 모든 키를 보낸다**(실측).
 * 따라서 "키 누락"은 **DTO 에서 필드를 지웠을 때만** 생기고, 그건 breaking change 인데
 * **아무도 모르게 지나간다.** nullable 대조는 위 칸만 보고 아래 칸을 못 본다.
 *
 * **이 테스트가 아래 칸을 덮는 유일한 장치다.**
 *
 * ## 왜 컨트롤러 슬라이스가 아니라 DTO 직렬화인가
 *
 * pm-lead 제안은 컨트롤러 슬라이스였는데 **DTO 를 실제 `ObjectMapper` 로 직렬화**하는 쪽을 택했다:
 * - **필드 제거·개명이 일어나는 층이 정확히 DTO 다.** 잡으려는 것 바로 옆에서 잡는다.
 * - 엔드포인트 15개에 mock 을 세우지 않고 **응답 DTO 전수**를 한 번에 덮는다.
 * - 같은 `ObjectMapper`(+ [JacksonDateTimeConfig]) 를 쓰므로 **원문은 동일**하다.
 *
 * ⚠️ **못 덮는 것**: 컨트롤러가 *다른 DTO 로 갈아타는* 경우. 그건 엔드포인트별 슬라이스 테스트
 * (`ChallengeCommandControllerTest` / `ChallengeDetailControllerTest` 등)가 본다.
 *
 * ## 🔴 개명이 제거보다 위험하다 — 모바일에서 **침묵이 두 겹**이다
 *
 * mobile-dev 실측(`KtorfitModule.provideJson()`): `ignoreUnknownKeys = true`,
 * `coerceInputValues` **미설정**(= `false`).
 *
 * 서버가 `betContent` → `bet` 으로 **개명**하면 모바일은:
 * ```
 * betContent 키 없음     →  기본값 "" 사용                 (침묵 1)
 * bet 키 도착(미지 키)   →  ignoreUnknownKeys 로 버림       (침묵 2)
 * 결과: 화면에 빈 내기.  예외 0건, 로그 0건.
 * ```
 * **새 필드가 실제로 도착하는데도 버려진다.** `ignoreUnknownKeys` 자체는 필요하지만(서버가 필드를
 * *추가*할 때 구버전 앱이 안 죽어야 한다) 그 관용이 **개명과 추가를 구별하지 못한다.**
 *
 * 이 테스트가 개명을 잡는 원리: 개명 = **옛 키 소멸 + 새 키 추가**이고 [assertKeys] 의 `missing`
 * 검사가 **소멸 쪽**에서 실패한다. 추가만 있으면 통과한다(의도).
 *
 * ## ⚠️ `RefreshResponse` 가 특히 중요하다
 *
 * mobile-dev 실측: **`/auth/refresh` 응답만 Ktorfit `ApiResult` 경로 밖**이다
 * (`KtorfitModule.kt:80` 에서 Ktor 원시 호출 → `response.body<RefreshResponse>()`).
 * 모바일이 세운 에러 처리·회귀 장치가 **이 경로엔 하나도 안 닿는다.**
 *
 * 가정 시나리오: 서버가 `data` 를 개명 → 모바일이 기본값 `RefreshData()` → `accessToken = ""`
 * → 그런데 `code` 는 200 이라 **성공 분기를 탄다** → `updateTokens("", "")` →
 * **예외도 로그도 없이 로그아웃 상태**(`TokenProviderImpl` 에 blank 가드 없음 — 실측).
 *
 * **서버에서 그 시나리오를 막는 게 아래 `RefreshResponse` 테스트다.**
 *
 * ## 규칙
 *
 * - **키가 사라지거나 이름이 바뀌면 실패한다.**
 * - **키가 늘어나는 것은 실패시키지 않는다** — breaking change 가 아니다.
 *   (다만 새 키가 nullable 이면 계약 §nullable 표에 올려야 한다.)
 * - 기대 집합을 손으로 적는 게 핵심이다. DTO 에서 파생시키면 **DTO 가 바뀔 때 기대도 같이 바뀌어**
 *   아무것도 검증하지 못한다.
 */
@JsonTest
@Import(JacksonDateTimeConfig::class)
class WireShapeContractTest {

    @Autowired
    lateinit var mapper: ObjectMapper

    // ─── 공통 ────────────────────────────────────────────────────

    /** 모든 응답이 [BaseResponse] 를 상속하므로 최상위에 항상 이 넷이 있다. */
    private val baseKeys = setOf("error", "code", "message")

    private fun keysOf(node: JsonNode): Set<String> = node.fieldNames().asSequence().toSet()

    /**
     * 최상위 키가 `data` + BaseResponse 3종인지 확인하고 `data` 를 돌려준다.
     *
     * `error`/`code`/`message` 가 사라지면 **모바일 `ApiResultCall` 이 code 를 못 읽어
     * 성공·실패 분기가 통째로 무너진다.** 그래서 매 응답마다 확인한다.
     */
    private fun dataOf(response: Any): JsonNode {
        val root = mapper.readTree(mapper.writeValueAsString(response))
        assertEquals(
            baseKeys + "data",
            keysOf(root),
            "최상위 키가 바뀌었다 — BaseResponse 상속이 깨졌거나 data 가 개명됐다",
        )
        return root.path("data")
    }

    /**
     * `data` 를 **갖지 않는** 응답의 wire shape 고정 (push-fcm).
     *
     * [dataOf] 를 쓸 수 없다 — 그쪽은 최상위 키를 `baseKeys + "data"` 로 단언하므로 여기서 쓰면
     * 오히려 실패한다. 두 헬퍼가 갈라져 있는 것 자체가 **"data 가 있는 응답"과 "없는 응답"이
     * 서로 다른 계약**이라는 사실을 코드로 드러낸다.
     *
     * 🔴 **`data` 는 없는 것이지 `null` 인 것이 아니다.** 이 구분이 모바일에서 다른 예외가 된다:
     * - 키 자체가 없음 → 기본값 없으면 `MissingFieldException`
     * - 키가 있고 값이 `null` → non-nullable 이면 `JsonConvertException`
     *
     * push-fcm 계약 초안이 `"data": null` 이라고 **서버가 보내지 않는 키를 보낸다고 적었다가**
     * 정정된 지점이라, 그 정정을 wire 로 잠근다.
     */
    private fun assertNoDataResponse(response: BaseResponse, where: String) {
        val root = mapper.readTree(mapper.writeValueAsString(response))
        assertEquals(
            baseKeys,
            keysOf(root),
            "$where — data 없는 응답에 키가 생기거나 사라졌다. `data` 를 추가했다면 계약(§1/§2)과 모바일 DTO 를 함께 고쳐라",
        )
    }

    private fun assertKeys(expected: Set<String>, actual: JsonNode, where: String) {
        val got = keysOf(actual)
        val missing = expected - got
        assertTrue(
            missing.isEmpty(),
            "$where — 🔴 키가 사라졌다(=breaking change): $missing / 현재 키=$got",
        )
        // 늘어난 키는 실패시키지 않는다. 다만 눈에는 띄게 남긴다.
        val added = got - expected
        if (added.isNotEmpty()) {
            println("ℹ️  $where — 키가 추가됐다(허용): $added. nullable 이면 계약 표에 올려라.")
        }
    }

    // ─── auth ────────────────────────────────────────────────────

    @Test
    fun `LoginResponse - 로그인 4필드`() {
        val data = dataOf(LoginResponse(LoginData("a", "r", 1L, true)))
        assertKeys(setOf("accessToken", "refreshToken", "userId", "isNewUser"), data, "LoginData")
    }

    @Test
    fun `RefreshResponse - 토큰 2필드`() {
        val data = dataOf(RefreshResponse(RefreshData("a", "r")))
        assertKeys(setOf("accessToken", "refreshToken"), data, "RefreshData")
    }

    /**
     * `PUT /users/me/fcm-token`, `DELETE /auth/logout`, `DELETE /users/me`(회원탈퇴 — mypage T-B2)
     * 는 **전부 `BaseResponse()` 를 그대로** 반환하므로 이 한 건이 세 엔드포인트를 덮는다.
     *
     * 🔴 새 엔드포인트를 위해 **같은 단언을 복제하지 않는다.** 고정하려는 것은 "누가 반환하는가"
     * 가 아니라 **타입 하나의 wire shape** 이라, 테스트를 늘리면 대상은 그대로인데 실패 지점만
     * 늘어난다. 합류시키고 이름·설명을 갱신하는 것이 맞다.
     *
     * ⚠️ *"어느 컨트롤러가 이 타입을 반환하는가"* 는 여기서 알 수 없다 — 그건 슬라이스 테스트
     * (`UserControllerTest` / `AuthControllerTest`)가 응답 원문으로 확인한다.
     */
    @Test
    fun `data 없는 응답 - fcm-token 등록과 logout 과 회원탈퇴`() {
        assertNoDataResponse(BaseResponse(), "BaseResponse (fcm-token 등록 / logout / 회원탈퇴 공통)")
    }

    // ─── user / record ───────────────────────────────────────────

    @Test
    fun `UserInfoResponse - 5필드 (points 포함)`() {
        val data = dataOf(UserInfoResponse(UserInfoData(1L, 10L, "닉", null, 1_000_000L)))
        assertKeys(setOf("id", "kakaoId", "nickname", "profileImageUrl", "points"), data, "UserInfoData")
        // point-bet §0.5 — points 는 JSON number(문자열 아님).
        assertTrue(data.path("points").isIntegralNumber, "points 는 JSON 정수여야 한다")
        assertEquals(1_000_000L, data.path("points").asLong())
    }

    @Test
    fun `RecordResponse - 전적 4필드`() {
        val data = dataOf(RecordResponse(RecordData(1, 2, 3, 4)))
        assertKeys(setOf("win", "lose", "draw", "currentStreak"), data, "RecordData")
    }

    // ─── ranking ─────────────────────────────────────────────────

    /**
     * 🔴 `profileImageUrl = null` 인 항목으로 고정한다 — 랭킹 목록에서 **프로필 없는 사용자가
     * 다수**라 이 필드는 대부분의 항목에서 null 로 흐른다. `@JsonInclude(NON_NULL)` 이 켜지면
     * 그 항목들에서 키가 통째로 사라지고, 모바일 실패 모드가 `JsonConvertException` →
     * `MissingFieldException` 으로 조용히 바뀐다 (#24 와 같은 축).
     *
     * `isMe` 도 함께 못박는다 — 앱이 "나" 를 찾는 유일한 신호가 이 키다(userId 대조가 아니라).
     * 사라지면 Kotlin `Boolean` 기본값이 없어 파싱이 터지거나, 있어도 아무도 강조되지 않는다.
     */
    @Test
    fun `LoserRankingResponse - 랭킹 목록 + 항목 9필드`() {
        val response = LoserRankingResponse(
            LoserRankingData(
                listOf(
                    LoserRankingItem(
                        rank = 1,
                        userId = 3L,
                        nickname = "준혁",
                        profileImageUrl = null,
                        isMe = false,
                        losses = 25,
                        lossRate = 78,
                        currentLossStreak = 7,
                        totalChallenges = 32,
                    ),
                    LoserRankingItem(
                        rank = 2,
                        userId = 1L,
                        nickname = "나",
                        profileImageUrl = "https://cdn.example.com/p/1.jpg",
                        isMe = true,
                        losses = 12,
                        lossRate = 30,
                        currentLossStreak = 0,
                        totalChallenges = 40,
                    ),
                ),
            ),
        )
        val data = dataOf(response)
        assertKeys(setOf("rankings"), data, "LoserRankingData")

        val item = data.path("rankings").first()
        assertKeys(
            setOf(
                "rank", "userId", "nickname", "profileImageUrl",
                "isMe", "losses", "lossRate", "currentLossStreak",
                "totalChallenges",
            ),
            item,
            "LoserRankingItem",
        )
        assertTrue(item.path("profileImageUrl").isNull, "profileImageUrl 키가 있고 값이 null 이어야 한다")
        // 키 부재와 값 null 은 모바일에서 서로 다른 예외라 원문까지 확인한다 (#24 선례).
        assertTrue(
            mapper.writeValueAsString(response).contains(""""profileImageUrl":null"""),
            "원문에 profileImageUrl 키가 null 값으로 남아 있어야 한다",
        )
    }

    // ─── friends ─────────────────────────────────────────────────

    @Test
    fun `FriendsResponse - 목록 + 항목 4필드`() {
        val data = dataOf(
            FriendsResponse(FriendsData(listOf(FriendItem(1L, "닉", null, LocalDateTime.of(2026, 8, 6, 0, 0))))),
        )
        assertKeys(setOf("friends"), data, "FriendsData")
        assertKeys(setOf("id", "nickname", "profileImageUrl", "since"), data.path("friends").first(), "FriendItem")
    }

    @Test
    fun `ReceivedFriendRequestsResponse - 목록 + 항목 + fromUser`() {
        val data = dataOf(
            ReceivedFriendRequestsResponse(
                ReceivedFriendRequestsData(
                    listOf(
                        ReceivedFriendRequestItem(
                            id = 1L,
                            fromUser = FromUser(2L, "닉", null),
                            requestedAt = LocalDateTime.of(2026, 8, 6, 0, 0),
                        ),
                    ),
                ),
            ),
        )
        assertKeys(setOf("requests"), data, "ReceivedFriendRequestsData")
        val item = data.path("requests").first()
        assertKeys(setOf("id", "fromUser", "requestedAt"), item, "ReceivedFriendRequestItem")
        assertKeys(setOf("id", "nickname", "profileImageUrl"), item.path("fromUser"), "FromUser")
    }

    @Test
    fun `UserSearchResponse - 검색 항목 5필드`() {
        val data = dataOf(
            UserSearchResponse(UserSearchData(listOf(UserSearchItem(1L, "닉", null, Relation.NONE, null)))),
        )
        assertKeys(setOf("users"), data, "UserSearchData")
        assertKeys(
            setOf("id", "nickname", "profileImageUrl", "relation", "pendingRequestId"),
            data.path("users").first(),
            "UserSearchItem",
        )
    }

    @Test
    fun `친구 요청 3종 응답`() {
        assertKeys(
            setOf("requestId", "status"),
            dataOf(SendFriendRequestResponse(SendFriendRequestData(1L, FriendshipStatus.PENDING))),
            "SendFriendRequestData",
        )
        assertKeys(
            setOf("friendshipId", "status"),
            dataOf(AcceptFriendRequestResponse(AcceptFriendRequestData(1L, FriendshipStatus.ACCEPTED))),
            "AcceptFriendRequestData",
        )
    }

    // ─── challenges ──────────────────────────────────────────────
    //
    // 🔴 group-challenge(2026-11-18)에서 **하위 호환 없이** 바뀐 shape 이다 — 사용자 확정 방침, 서버·앱 동시 배포.
    //    `opponent` → `others[]`, 상세 `me`/`opponent`/`myResult`/`forfeitedBy` → `participants[]`, 보관함 `opponent*` →
    //    `others[]`, 기권 `result` 삭제, 인증 현황 API 삭제(상세 `participants[].verification`). 아래 기대 집합은 그 계약
    //    (group-challenge api-contract)을 손으로 옮긴 것이다.

    /**
     * 🔴 **진행 중 카드로 고정한다** — `myResult` 가 **null 인 인스턴스**다.
     *
     * `myResult` 는 홈 카드의 **다수(진행 중)에서 항상 null** 이다. `@JsonInclude(NON_NULL)` 이 켜지는 순간
     * **카드 대부분에서 키가 통째로 사라진다** — 모바일 실패 모드가 `JsonConvertException` → `MissingFieldException`
     * 으로 조용히 바뀐다(#24). 값이 채워진 인스턴스로 고정하면 그 사고를 이 테스트가 못 본다.
     */
    @Test
    fun `ActiveChallengeResponse - 홈 카드 7필드 + me 객체 + others 배열 (진행 중 = myResult null)`() {
        val response = ActiveChallengeResponse(
            ActiveChallengeListData(
                listOf(
                    ActiveChallengeDto(
                        challengeId = 1L,
                        status = ChallengeStatus.IN_PROGRESS,
                        myResult = null,
                        deadline = LocalDateTime.of(2026, 8, 7, 0, 0),
                        betType = BetType.TEXT,
                        betContent = "b",
                        betPoint = null,
                        myPayout = null,
                        myNetTransfer = null,
                        me = ActiveChallengeMeDto(mission = "m", verificationStatus = VerificationStatus.PENDING),
                        others = listOf(
                            ActiveChallengeOtherDto(
                                userId = 2L,
                                nickname = "n",
                                // null 이어도 키가 남는지 본다 — 카카오 프로필 없는 사용자가 흔하다.
                                profileImageUrl = null,
                                mission = "om",
                                verificationStatus = VerificationStatus.PENDING,
                                forfeited = false,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val data = dataOf(response)
        assertKeys(setOf("activeChallenges"), data, "ActiveChallengeListData")

        val card = data.path("activeChallenges").first()
        assertKeys(
            setOf(
                "challengeId", "status", "myResult", "deadline", "betType", "betContent", "betPoint", "myPayout",
                "myNetTransfer", "me", "others",
            ),
            card,
            "ActiveChallengeDto",
        )
        assertKeys(setOf("mission", "verificationStatus"), card.path("me"), "ActiveChallengeMeDto")
        assertTrue(card.path("others").isArray, "others 는 배열이다 — 1:1 도 원소 1개")
        assertKeys(
            setOf("userId", "nickname", "profileImageUrl", "mission", "verificationStatus", "forfeited"),
            card.path("others").first(),
            "ActiveChallengeOtherDto",
        )
        assertTrue(card.path("others").first().path("profileImageUrl").isNull, "profileImageUrl 키가 있고 값이 null 이어야 한다")
        // status 는 non-null 이다 — 카드가 결과 표시로 갈아탈 유일한 신호라 값까지 본다 (계약 §2.2).
        assertEquals("IN_PROGRESS", card.path("status").asText())
        assertTrue(card.path("myResult").isNull, "myResult 키가 있고 값이 null 이어야 한다")
        val raw = mapper.writeValueAsString(response)
        assertTrue(raw.contains(""""myResult":null"""), "원문에 myResult 가 null 값으로 남아야 한다. actual=$raw")
    }

    /** 판정된 카드의 `myResult`(내 시점). 🔴 `LOSE` 로 접히지 않고 `"BOTH_LOSE"` 로 나간다(`Outcome` KDoc). */
    @Test
    fun `ActiveChallengeResponse - 판정된 카드는 myResult 가 BOTH_LOSE 그대로 나간다`() {
        val data = dataOf(
            ActiveChallengeResponse(
                ActiveChallengeListData(
                    listOf(
                        ActiveChallengeDto(
                            challengeId = 2L,
                            status = ChallengeStatus.COMPLETED,
                            myResult = Outcome.BOTH_LOSE,
                            deadline = LocalDateTime.of(2026, 8, 7, 0, 0),
                            betType = BetType.POINT,
                            betContent = null,
                            betPoint = 10_000L,
                            myPayout = 0L,
                            myNetTransfer = -10_000L,
                            me = ActiveChallengeMeDto(mission = "m", verificationStatus = VerificationStatus.FAILED),
                            others = listOf(
                                ActiveChallengeOtherDto(2L, "n", "https://cdn/u/2.jpg", "om", VerificationStatus.FAILED, forfeited = false),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val card = data.path("activeChallenges").first()
        assertEquals("COMPLETED", card.path("status").asText())
        assertEquals("BOTH_LOSE", card.path("myResult").asText())
        // point-bet §0.4 — POINT 판: betContent 는 키째 null, betPoint·myPayout 은 JSON number(정산 후 0 포함).
        assertEquals("POINT", card.path("betType").asText())
        assertTrue(card.has("betContent") && card.path("betContent").isNull, "POINT 의 betContent 는 키가 있고 null")
        assertTrue(card.path("betPoint").isIntegralNumber)
        assertEquals(10_000L, card.path("betPoint").asLong())
        assertTrue(card.path("myPayout").isIntegralNumber, "정산 후 myPayout 은 0 이어도 number")
        assertEquals(0L, card.path("myPayout").asLong())
        // point-ledger §7-1 — 종료된 포인트 판의 myNetTransfer 는 JSON number(음수 = 줄 돈 생김).
        assertTrue(card.path("myNetTransfer").isIntegralNumber)
        assertEquals(-10_000L, card.path("myNetTransfer").asLong())
    }

    /**
     * 계약서 보관함 — 한 달치 (mypage T-B1, 2026-08-28 월 단위 개정 → group-challenge 카드 6필드).
     *
     * 🔴 **data 가 3키인 것과 카드 모양이 각각 계약이다.** `opponentNickname`·`opponentMission` 이 `others[]` 로
     * 바뀌었다(group-challenge 계약 §11). 세 시간 필드는 값까지 본다 — 배열로 새는 회귀가 실제로 있었다.
     */
    @Test
    fun `ChallengeHistoryResponse - 월 3키 + 카드 6필드 + others 배열`() {
        val response = ChallengeHistoryResponse(
            ChallengeHistoryMonthData(
                month = YearMonth.of(2026, 8),
                firstArchivedMonth = YearMonth.of(2026, 3),
                histories = listOf(
                    ChallengeHistoryDto(
                        challengeId = 1001L,
                        challengeDate = LocalDate.of(2026, 8, 24),
                        myMission = "오늘 운동 1시간 하기",
                        others = listOf(ChallengeHistoryOtherDto(nickname = "민수", mission = "책 30페이지 읽기")),
                        betType = BetType.TEXT,
                        betContent = "커피 사기",
                        betPoint = null,
                        myPayout = null,
                        myNetTransfer = null,
                        myResult = Outcome.BOTH_LOSE,
                    ),
                ),
            ),
        )
        val data = dataOf(response)
        assertKeys(setOf("month", "firstArchivedMonth", "histories"), data, "ChallengeHistoryMonthData")

        // 🔴 `yyyy-MM` 평문 문자열. WIRE_MONTH 가 빠지면 `[2026,8]` 배열이 된다.
        assertEquals("2026-08", data.path("month").asText())
        assertEquals("2026-03", data.path("firstArchivedMonth").asText())

        val card = data.path("histories").first()
        assertKeys(
            setOf(
                "challengeId", "challengeDate", "myMission", "others", "betType", "betContent", "betPoint", "myPayout",
                "myNetTransfer", "myResult",
            ),
            card,
            "ChallengeHistoryDto",
        )
        assertKeys(setOf("nickname", "mission"), card.path("others").first(), "ChallengeHistoryOtherDto")
        assertEquals("2026-08-24", card.path("challengeDate").asText())
        // 🔴 BOTH_LOSE 는 LOSE 로 접히지 않고 그대로 나간다 (`Outcome` KDoc).
        assertEquals("BOTH_LOSE", card.path("myResult").asText())
        // TEXT 판 — betPoint·myPayout 은 null 이어도 키가 남는다(§0.4).
        assertEquals("TEXT", card.path("betType").asText())
        assertTrue(card.has("betPoint") && card.path("betPoint").isNull)
        assertTrue(card.has("myPayout") && card.path("myPayout").isNull)
        // point-ledger §7-1 — TEXT 면 myNetTransfer 키째 null.
        assertTrue(card.has("myNetTransfer") && card.path("myNetTransfer").isNull)
    }

    /**
     * 🔴 보관함은 **빌 수 있다** — 빈 배열이 실제로 직렬화되는지까지 본다. 그때도 `month`·`firstArchivedMonth` 는
     * 함께 나가야 한다.
     */
    @Test
    fun `ChallengeHistoryResponse - 빈 달도 month 와 하한 신호를 함께 낸다`() {
        val response = ChallengeHistoryResponse(
            ChallengeHistoryMonthData(
                month = YearMonth.of(2026, 4),
                firstArchivedMonth = YearMonth.of(2026, 3),
                histories = emptyList(),
            ),
        )
        val data = dataOf(response)

        assertKeys(setOf("month", "firstArchivedMonth", "histories"), data, "ChallengeHistoryMonthData (빈 달)")
        assertEquals("2026-04", data.path("month").asText())
        assertEquals("2026-03", data.path("firstArchivedMonth").asText())
        assertTrue(
            mapper.writeValueAsString(response).contains(""""histories":[]"""),
            "원문에 histories 가 빈 배열로 남아 있어야 한다",
        )
    }

    /** 🔴 **`firstArchivedMonth` 가 `null` 이어도 키는 남는다** — 기록 0건 계정. */
    @Test
    fun `ChallengeHistoryResponse - firstArchivedMonth 는 null 이어도 키가 남는다`() {
        val response = ChallengeHistoryResponse(
            ChallengeHistoryMonthData(
                month = YearMonth.of(2026, 8),
                firstArchivedMonth = null,
                histories = emptyList(),
            ),
        )

        assertKeys(setOf("month", "firstArchivedMonth", "histories"), dataOf(response), "ChallengeHistoryMonthData (기록 0건)")
        assertTrue(
            mapper.writeValueAsString(response).contains(""""firstArchivedMonth":null"""),
            "null 이어도 키가 원문에 남아 있어야 한다",
        )
    }

    @Test
    fun `ReceivedChallengesResponse - 받은 도전장 9필드 + opponent 객체 + members 배열`() {
        val data = dataOf(
            ReceivedChallengesResponse(
                ReceivedChallengesData(
                    listOf(
                        ReceivedChallengeItem(
                            challengeId = 1L,
                            betType = BetType.TEXT,
                            betContent = "b",
                            betPoint = null,
                            challengeDate = LocalDate.of(2026, 8, 6),
                            deadline = LocalDateTime.of(2026, 8, 7, 0, 0),
                            createdAt = LocalDateTime.of(2026, 8, 6, 12, 0),
                            opponent = ReceivedChallengeOpponentDto(
                                id = 2L,
                                nickname = "n",
                                profileImageUrl = null,
                                mission = "m",
                            ),
                            participantCount = 3,
                            members = listOf(memberDto()),
                        ),
                    ),
                ),
            ),
        )
        assertKeys(setOf("challenges"), data, "ReceivedChallengesData")
        val item = data.path("challenges").first()
        assertKeys(
            setOf(
                "challengeId", "betType", "betContent", "betPoint", "challengeDate", "deadline", "createdAt", "opponent",
                "participantCount", "members",
            ),
            item,
            "ReceivedChallengeItem",
        )
        assertKeys(setOf("id", "nickname", "profileImageUrl", "mission"), item.path("opponent"), "ReceivedChallengeOpponentDto")
        assertKeys(memberKeys, item.path("members").first(), "MemberDto")
        // 🔴 G29 — rejectRule 은 삭제된 키다. assertKeys 는 늘어난 키를 허용하므로 따로 본다.
        assertTrue(!item.has("rejectRule"), "받은 도전장에 삭제된 rejectRule 키가 다시 나간다")
    }

    /** 시작 대기 (group-challenge 계약 §8). `canStartNow` 는 non-null Boolean 이고 값까지 본다. */
    @Test
    fun `WaitingChallengesResponse - 시작 대기 8필드 + members 배열`() {
        val data = dataOf(
            WaitingChallengesResponse(
                WaitingChallengesData(
                    listOf(
                        WaitingChallengeItem(
                            challengeId = 24L,
                            sentByMe = true,
                            canStartNow = true,
                            myMission = "운동",
                            betType = BetType.POINT,
                            betContent = null,
                            betPoint = 5_000L,
                            deadline = LocalDateTime.of(2026, 11, 21, 0, 0),
                            members = listOf(memberDto()),
                        ),
                    ),
                ),
            ),
        )
        assertKeys(setOf("challenges"), data, "WaitingChallengesData")
        val item = data.path("challenges").first()
        assertKeys(
            setOf(
                "challengeId", "sentByMe", "canStartNow", "myMission", "betType", "betContent", "betPoint",
                "deadline", "members",
            ),
            item,
            "WaitingChallengeItem",
        )
        // 🔴 Boolean 은 is 접두어 규칙과 무관하게 그대로의 이름으로 나가야 한다.
        assertEquals(true, item.path("canStartNow").asBoolean(false))
        assertEquals(true, item.path("sentByMe").asBoolean(false))
        assertTrue(!item.has("rejectRule"), "시작 대기에 삭제된 rejectRule 키가 다시 나간다(G29)")
        assertEquals("2026-11-21 00:00:00", item.path("deadline").asText())
        assertKeys(memberKeys, item.path("members").first(), "MemberDto")
        assertEquals(false, item.path("members").first().path("isChallenger").asBoolean(true), "isChallenger 키 그대로")
    }

    @Test
    fun `챌린지 명령 응답 4종`() {
        assertKeys(
            setOf("challengeId", "status", "challengeDate", "deadline"),
            dataOf(
                ChallengeCreateResponse(
                    ChallengeCreateData(1L, ChallengeStatus.PENDING, LocalDate.of(2026, 8, 6), LocalDateTime.of(2026, 8, 7, 0, 0)),
                ),
            ),
            "ChallengeCreateData",
        )
        assertKeys(
            setOf("challengeId", "status"),
            dataOf(
                com.lwg.challenge.controller.challenge.dto.AcceptChallengeResponse(
                    ChallengeStatusData(1L, ChallengeStatus.IN_PROGRESS),
                ),
            ),
            "ChallengeStatusData",
        )
        assertKeys(
            setOf("challengeId", "status"),
            dataOf(StartChallengeResponse(ChallengeStatusData(1L, ChallengeStatus.IN_PROGRESS))),
            "ChallengeStatusData (지금 시작)",
        )
        assertKeys(
            setOf("challengeId"),
            dataOf(CancelChallengeResponse(CancelChallengeData(1L))),
            "CancelChallengeData",
        )
    }

    /**
     * notification-landing N7 §1 — `GET /challenges/bet-eligibility`.
     * 🔴 잔액 숫자가 어디에도 없다(계약 §0) — 항목 키 집합을 **정확히** 고정해 잔액 필드가 끼어들면 실패시킨다.
     */
    @Test
    fun `BetEligibilityResponse - betPoint + items 배열, 항목은 userId·canBet 뿐`() {
        val data = dataOf(
            BetEligibilityResponse(
                BetEligibilityData(10_000L, listOf(BetEligibilityItem(12L, true), BetEligibilityItem(15L, false)), listOf(NonFriendPair(12L, 15L))),
            ),
        )
        // point-ledger §7 — nonFriendPairs 키 추가(additive). 원소는 배열이 아니라 객체 {userIdA, userIdB}.
        assertEquals(setOf("betPoint", "items", "nonFriendPairs"), keysOf(data), "BetEligibilityData 키 집합 고정")
        assertEquals(setOf("userIdA", "userIdB"), keysOf(data.path("nonFriendPairs").first()), "NonFriendPair 는 객체")
        assertEquals(12L, data.path("nonFriendPairs").first().path("userIdA").asLong())
        assertEquals(setOf("userId", "canBet"), keysOf(data.path("items").first()), "BetEligibilityItem 키 집합 고정 — 잔액 필드 금지")
        assertTrue(data.path("betPoint").isIntegralNumber)
        assertTrue(data.path("items").first().path("canBet").isBoolean, "canBet 은 JSON boolean")
    }

    @Test
    fun `ChallengeDetailResponse - 상세 9필드 + participants 배열 + 계약서 2필드`() {
        val data = dataOf(ChallengeDetailResponse(detailData()))
        assertKeys(detailKeys, data, "ChallengeDetailData")
        assertKeys(participantKeys, data.path("participants").first(), "ParticipantDto")
        assertKeys(setOf("content", "isFinalized"), data.path("contract"), "ContractDto")
        // 🔴 `isMe` / `isChallenger` / `isFinalized` 는 is 접두어를 단 채 나가야 한다 — Jackson Kotlin 모듈이 접두어를
        //    떼면 앱 DTO 가 기본값 없이 받는 키가 사라진다.
        val me = data.path("participants").first()
        assertEquals(true, me.path("isMe").asBoolean(false))
        assertEquals(true, me.path("isChallenger").asBoolean(false))
        assertEquals("SIGNED", me.path("response").asText())
        assertEquals("2026-08-03 11:20:00", me.path("signedAt").asText())
        assertEquals(false, data.path("canStartNow").asBoolean(true))
        assertTrue(!data.has("rejectRule"), "상세에 삭제된 rejectRule 키가 다시 나간다(G29)")
        // TEXT 판 — settlementSentence 는 키 존재 + null (P15, POINT ⟺ non-null).
        assertTrue(data.has("settlementSentence") && data.path("settlementSentence").isNull, "TEXT 상세의 settlementSentence 는 키 존재 + null")
    }

    /** P15 — POINT 상세의 settlementSentence 는 non-null 문자열이다. */
    @Test
    fun `ChallengeDetailResponse - POINT 판은 settlementSentence 가 문자열로 나간다`() {
        val sentence = "판돈은 이기거나 비긴 사람이 나눠 갖고, 그런 사람이 없으면 기권하지 않은 사람끼리 돌려받는다. 기권하면 건 포인트를 돌려받지 못한다."
        val data = dataOf(
            ChallengeDetailResponse(
                detailData().copy(betType = BetType.POINT, betContent = null, betPoint = 10_000L, pot = 20_000L, settlementSentence = sentence),
            ),
        )
        assertKeys(detailKeys, data, "ChallengeDetailData (POINT)")
        assertTrue(data.path("settlementSentence").isTextual, "settlementSentence 는 문자열")
        assertEquals(sentence, data.path("settlementSentence").asText())
        assertTrue(!data.has("rejectRule"), "상세에 삭제된 rejectRule 키가 다시 나간다(G29)")
    }

    /**
     * 🔴 null 인 필드도 **키는 남아야 한다** (#24). 시작 전 대기자 — 미션·서명·결과·인증이 전부 null 인 참가자 —
     * 와 계약서 없는 상세가 최대 null 인스턴스다.
     */
    @Test
    fun `null 인 필드도 키는 남는다`() {
        val waiting = participantDto().copy(
            userId = 3L,
            isMe = false,
            isChallenger = false,
            response = ParticipantResponse.WAITING,
            profileImageUrl = null,
            mission = null,
            signature = null,
            signedAt = null,
            outcome = null,
            verification = null,
        )
        val data = dataOf(ChallengeDetailResponse(detailData().copy(contract = null, participants = listOf(participantDto(), waiting))))
        assertKeys(detailKeys, data, "ChallengeDetailData (null 최대)")
        assertTrue(data.path("contract").isNull, "contract 키가 있고 값이 null 이어야 한다")
        val p = data.path("participants")[1]
        assertKeys(participantKeys, p, "ParticipantDto (대기자)")
        assertTrue(data.path("ruleSentence").isNull, "ruleSentence 키가 있고 값이 null 이어야 한다 — 앱이 이 값으로 행 표시를 정한다")
        // TEXT 판 — betPoint·pot 은 null 이어도 키가 남는다(point-bet §0.4).
        assertTrue(data.path("betPoint").isNull, "betPoint 키가 있고 값이 null 이어야 한다")
        assertTrue(data.path("pot").isNull, "pot 키가 있고 값이 null 이어야 한다")
        listOf("profileImageUrl", "mission", "signature", "signedAt", "outcome", "verification", "payout").forEach {
            assertTrue(p.path(it).isNull, "$it 키가 있고 값이 null 이어야 한다")
        }
        val raw = mapper.writeValueAsString(ChallengeDetailResponse(detailData().copy(participants = listOf(waiting))))
        assertTrue(raw.contains(""""verification":null"""), "원문에 verification 이 null 값으로 남아야 한다")
        assertTrue(raw.contains(""""outcome":null"""), "원문에 outcome 이 null 값으로 남아야 한다")
    }

    /**
     * 🔴 삭제된 키가 **되살아나지 않는다** — 하위 호환 없음 방침에서 옛 키가 남으면 앱이 어느 쪽을 믿을지 고르게 된다
     * (같은 사실의 두 출처). 상세의 `me`·`opponent`·`myResult`·`forfeitedBy`, 계약서 서명 4필드.
     */
    @Test
    fun `상세에서 삭제된 옛 키가 나가지 않는다`() {
        val data = dataOf(ChallengeDetailResponse(detailData()))
        listOf("me", "opponent", "myResult", "forfeitedBy").forEach {
            assertTrue(!data.has(it), "상세에 삭제된 키 $it 가 다시 나간다")
        }
        listOf("mySignature", "mySignedAt", "opponentSignature", "opponentSignedAt").forEach {
            assertTrue(!data.path("contract").has(it), "계약서에 삭제된 키 $it 가 다시 나간다")
        }
    }

    /**
     * 기권 응답 4필드 (challenge-forfeit 계약 §1 → group-challenge 계약 §7).
     *
     * 🔴 역할 기준 `result` 는 **삭제**됐다(N명에서 정의되지 않는다). `completedAt` 은 진행 중 그룹에서 null 이라
     * 키가 남는지까지 본다.
     */
    @Test
    fun `ForfeitChallengeResponse - 기권 확정 4필드`() {
        val data = dataOf(
            ForfeitChallengeResponse(
                ForfeitChallengeData(
                    challengeId = 1001L,
                    status = ChallengeStatus.COMPLETED,
                    myResult = Outcome.LOSE,
                    completedAt = LocalDateTime.of(2026, 9, 5, 14, 23, 11),
                ),
            ),
        )
        assertKeys(setOf("challengeId", "status", "myResult", "completedAt"), data, "ForfeitChallengeData")
        assertTrue(!data.has("result"), "삭제된 역할 기준 result 가 다시 나간다")
        // ADR-0010 — `T` 도 `Z` 도 오프셋도 밀리초도 없다. 모바일 파서가 `T` 를 받으면 실패한다.
        assertEquals("2026-09-05 14:23:11", data.path("completedAt").asText(), "completedAt 표기")

        val continuing = dataOf(
            ForfeitChallengeResponse(ForfeitChallengeData(1002L, ChallengeStatus.IN_PROGRESS, Outcome.LOSE, completedAt = null)),
        )
        assertEquals("IN_PROGRESS", continuing.path("status").asText())
        assertTrue(continuing.path("completedAt").isNull, "진행 중 그룹 기권 — completedAt 키가 있고 값이 null 이어야 한다")
    }

    // ─── verification (challenge-verification → 상세 participants[].verification) ──

    @Test
    fun `SubmitVerificationResponse - 제출 확정 3필드`() {
        val data = dataOf(
            SubmitVerificationResponse(
                SubmitVerificationData(7L, VerificationStatus.VERIFIED, LocalDateTime.of(2026, 8, 14, 15, 32, 10)),
            ),
        )
        assertKeys(setOf("challengeId", "status", "verifiedAt"), data, "SubmitVerificationData")
        assertEquals("2026-08-14 15:32:10", data.path("verifiedAt").asText())
    }

    /** 인증 5필드는 삭제된 인증 현황 API 의 `me`/`opponent` 와 같은 모양으로 참가자 안에 실린다(계약 §6). */
    private fun verificationOf(v: PartyVerificationDto): JsonNode =
        dataOf(ChallengeDetailResponse(detailData().copy(participants = listOf(participantDto().copy(verification = v)))))
            .path("participants").first().path("verification")

    private val verificationKeys = setOf("status", "photoUrl", "verifiedAt", "photoDeleted", "aiReason")

    @Test
    fun `PartyVerificationDto - 참가자 안의 인증 5필드`() {
        val v = verificationOf(verifiedDto())
        assertKeys(verificationKeys, v, "PartyVerificationDto")
        assertEquals("2026-08-14 15:32:10", v.path("verifiedAt").asText())
        assertEquals("/api/v1/challenges/7/photos/1", v.path("photoUrl").asText())
    }

    /**
     * `photoDeleted` 는 **non-null Boolean 이고 기본이 `false`** 다 (mypage T-B1 부록 A).
     * 🔴 키가 사라지면 모바일 `Boolean` 에 기본값이 없어 파싱이 터진다.
     */
    @Test
    fun `PartyVerificationDto - photoDeleted 는 키가 있고 기본이 false 다`() {
        val v = verificationOf(verifiedDto())
        assertTrue(v.path("photoDeleted").isBoolean, "photoDeleted 는 Boolean 이어야 한다")
        assertEquals(false, v.path("photoDeleted").asBoolean())
        assertEquals(false, verificationOf(pendingDto()).path("photoDeleted").asBoolean())
    }

    /** 탈퇴로 사진이 지워진 쪽은 `photoUrl = null` 인 채 `photoDeleted = true` 로 나간다. */
    @Test
    fun `PartyVerificationDto - 탈퇴로 지워진 사진은 photoUrl null 에 photoDeleted true 다`() {
        val v = verificationOf(verifiedDto().copy(photoUrl = null, photoDeleted = true))

        assertEquals("VERIFIED", v.path("status").asText(), "탈퇴는 row 를 보존한다 — status 는 그대로다")
        assertTrue(v.path("photoUrl").isNull, "key 가 지워졌으므로 경로도 null 이다")
        assertEquals(true, v.path("photoDeleted").asBoolean())
    }

    /** 🔴 아직 인증하지 않은 쪽은 두 필드가 전부 `null` 이다. **키는 남아야 한다**(#24 와 같은 축). */
    @Test
    fun `PENDING 인 쪽도 photoUrl 키가 null 로 남는다`() {
        val v = verificationOf(pendingDto())
        assertKeys(verificationKeys, v, "PartyVerificationDto (PENDING)")
        assertTrue(v.path("photoUrl").isNull, "photoUrl 키가 있고 값이 null 이어야 한다")
        assertTrue(v.path("verifiedAt").isNull)
        assertTrue(v.path("aiReason").isNull, "aiReason 키가 있고 값이 null 이어야 한다")
        val raw = mapper.writeValueAsString(
            ChallengeDetailResponse(detailData().copy(participants = listOf(participantDto().copy(verification = pendingDto())))),
        )
        assertTrue(raw.contains(""""photoUrl":null"""), "원문에 photoUrl 키가 null 값으로 남아 있어야 한다")
        assertTrue(raw.contains(""""aiReason":null"""), "원문에 aiReason 키가 null 값으로 남아 있어야 한다")
    }

    /** 🔴 **AI 반려는 `status = FAILED` 에 사유와 사진 경로가 함께 나간다** (ai-verification). */
    @Test
    fun `PartyVerificationDto - AI 반려는 FAILED 에 사유와 사진 경로가 함께 나간다`() {
        val v = verificationOf(
            verifiedDto().copy(
                status = VerificationStatus.FAILED,
                aiReason = "책상 위 커피잔 사진으로, 미션(주 3회 운동) 수행 증거로 보기 어려워요.",
            ),
        )

        assertEquals("FAILED", v.path("status").asText())
        assertTrue(v.path("aiReason").isTextual, "반려 사유가 문자열로 나가야 한다")
        assertTrue(
            !v.path("photoUrl").isNull,
            "반려돼도 사진 경로는 남는다 — 판정의 근거를 숨기면 사용자가 무엇이 반려됐는지 못 본다",
        )
        assertEquals(false, v.path("photoDeleted").asBoolean(), "반려는 삭제가 아니다")
    }

    /**
     * point-bet §0.2·§0.4·§0.5 — POINT 판 상세. `betContent` 는 키째 null, `betPoint`·`pot`·`payout` 은 **JSON number**
     * (문자열 아님). 정산된 SIGNED 참가자는 받은 게 없어도 `0`, 미서명은 null.
     */
    @Test
    fun `ChallengeDetailResponse - POINT 판은 betContent null + betPoint pot payout 이 JSON number`() {
        val loser = participantDto().copy(userId = 2L, isMe = false, isChallenger = false, outcome = Outcome.LOSE, payout = 0L)
        val rejected = participantDto().copy(
            userId = 3L, isMe = false, isChallenger = false, response = ParticipantResponse.REJECTED,
            mission = null, signature = null, signedAt = null, verification = null, payout = null,
        )
        val winner = participantDto().copy(outcome = Outcome.WIN, payout = 20_000L)
        val response = ChallengeDetailResponse(
            detailData().copy(
                status = ChallengeStatus.COMPLETED,
                betType = BetType.POINT,
                betContent = null,
                betPoint = 10_000L,
                pot = 20_000L,
                participants = listOf(winner, loser, rejected),
            ),
        )
        val data = dataOf(response)
        assertKeys(detailKeys, data, "ChallengeDetailData (POINT)")
        assertEquals("POINT", data.path("betType").asText())
        assertTrue(data.has("betContent") && data.path("betContent").isNull, "POINT 의 betContent 는 키가 있고 null")
        assertTrue(data.path("betPoint").isIntegralNumber)
        assertTrue(data.path("pot").isIntegralNumber)
        assertEquals(20_000L, data.path("pot").asLong())
        val ps = data.path("participants")
        assertTrue(ps[0].path("payout").isIntegralNumber)
        assertEquals(20_000L, ps[0].path("payout").asLong())
        assertTrue(ps[1].path("payout").isIntegralNumber, "받은 게 없는 SIGNED 는 0 (null 아님)")
        assertEquals(0L, ps[1].path("payout").asLong())
        assertTrue(ps[2].has("payout") && ps[2].path("payout").isNull, "미서명은 payout null")
        val raw = mapper.writeValueAsString(response)
        assertTrue(raw.contains(""""betContent":null"""), "원문에 betContent 가 null 로 남아야 한다. actual=$raw")
        assertTrue(raw.contains(""""betPoint":10000"""), "betPoint 는 따옴표 없는 number. actual=$raw")
        assertTrue(raw.contains(""""pot":20000"""), "pot 은 따옴표 없는 number. actual=$raw")
    }

    /** 🔴 옛 `bet` 키가 어느 목록에서도 되살아나지 않는다 — §0.2 는 `bet` 을 삭제하고 3필드로 통일했다. */
    @Test
    fun `옛 bet 키는 어떤 응답에도 없다`() {
        val active = ActiveChallengeDto(
            challengeId = 1L, status = ChallengeStatus.IN_PROGRESS, myResult = null,
            deadline = LocalDateTime.of(2026, 8, 7, 0, 0),
            betType = BetType.TEXT, betContent = "b", betPoint = null, myPayout = null, myNetTransfer = null,
            me = ActiveChallengeMeDto(mission = "m", verificationStatus = VerificationStatus.PENDING),
            others = emptyList(),
        )
        val raw = mapper.writeValueAsString(ActiveChallengeResponse(ActiveChallengeListData(listOf(active))))
        assertTrue(!raw.contains(""""bet":"""), "옛 bet 키가 남아 있다. actual=$raw")
    }

    // ─── fixtures ────────────────────────────────────────────────

    private val detailKeys = setOf(
        "challengeId", "status", "challengeDate", "deadline", "betType", "betContent", "betPoint", "pot",
        "ruleSentence", "settlementSentence", "canStartNow", "participants", "contract", "myTransfers",
    )

    private val participantKeys = setOf(
        "userId", "nickname", "profileImageUrl", "isMe", "isChallenger", "response",
        "mission", "signature", "signedAt", "forfeited", "outcome", "verification", "payout",
    )

    private val memberKeys = setOf("userId", "nickname", "profileImageUrl", "isChallenger", "response")

    private fun memberDto() = MemberDto(
        userId = 43L,
        nickname = "지연",
        profileImageUrl = null,
        isChallenger = false,
        response = ParticipantResponse.WAITING,
    )

    private fun verifiedDto() = PartyVerificationDto(
        status = VerificationStatus.VERIFIED,
        photoUrl = "/api/v1/challenges/7/photos/1",
        verifiedAt = LocalDateTime.of(2026, 8, 14, 15, 32, 10),
        // 정상 사용자 — 사진이 살아 있다. 탈퇴 케이스는 별도 테스트에서 copy 로 만든다.
        photoDeleted = false,
        // 통과했거나 판별 전이다. 반려 케이스는 별도 테스트에서 copy 로 만든다.
        aiReason = null,
    )

    private fun pendingDto() = PartyVerificationDto(
        status = VerificationStatus.PENDING,
        photoUrl = null,
        verifiedAt = null,
        photoDeleted = false,
        aiReason = null,
    )

    private fun participantDto() = ParticipantDto(
        userId = 1L,
        nickname = "이우건",
        profileImageUrl = "https://cdn/u/1.jpg",
        isMe = true,
        isChallenger = true,
        response = ParticipantResponse.SIGNED,
        mission = "운동",
        signature = """{"v":1,"g":1000,"s":[[1,2]]}""",
        signedAt = LocalDateTime.of(2026, 8, 3, 11, 20),
        forfeited = false,
        outcome = null,
        verification = verifiedDto(),
        payout = null,
    )

    // ─── friend-record ───────────────────────────────────────────

    @Test
    fun `FriendRecordResponse - friend 3필드 + score 4값 + ongoing 9필드 (미션 null 이어도 키가 남는다)`() {
        val response = FriendRecordResponse(
            FriendRecordData(
                friend = FriendProfileDto(userId = 42L, nickname = "수아", profileImageUrl = null),
                score = FriendScoreDto(myWins = 2, friendWins = 1, draws = 1, bothLose = 1),
                ongoing = listOf(
                    FriendOngoingDto(
                        challengeId = 33L,
                        status = ChallengeStatus.PENDING,
                        sentByMe = false,
                        myResponse = ParticipantResponse.WAITING,
                        deadline = LocalDateTime.of(2026, 11, 23, 0, 0),
                        myMission = null,
                        friendMission = "물 2L 마시기",
                        betType = BetType.TEXT,
                        betContent = "밥 사기",
                        betPoint = null,
                        participantCount = 3,
                    ),
                ),
            ),
        )
        val data = dataOf(response)
        assertKeys(setOf("friend", "score", "ongoing"), data, "FriendRecordData")
        assertKeys(setOf("userId", "nickname", "profileImageUrl"), data.path("friend"), "FriendProfileDto")
        assertKeys(setOf("myWins", "friendWins", "draws", "bothLose"), data.path("score"), "FriendScoreDto")

        val card = data.path("ongoing").first()
        assertKeys(
            setOf(
                "challengeId", "status", "sentByMe", "myResponse", "deadline", "myMission", "friendMission",
                "betType", "betContent", "betPoint", "participantCount",
            ),
            card,
            "FriendOngoingDto",
        )
        // 🔴 `sentByMe` 는 is 접두어 없이 그대로 나가야 한다 — 앱 DTO 가 기본값 없이 받는 키다.
        assertEquals(false, card.path("sentByMe").asBoolean(true))
        assertTrue(card.path("myMission").isNull)
        // ADR-0010 — T 없는 KST 평문
        assertEquals("2026-11-23 00:00:00", card.path("deadline").asText())
    }

    @Test
    fun `FriendChallengesResponse - 목록 3키 + 카드 7필드, 끝 페이지도 nextChallengeId 키가 남는다`() {
        val response = FriendChallengesResponse(
            FriendChallengesData(
                challenges = listOf(
                    FriendChallengeDto(
                        challengeId = 19L,
                        challengeDate = LocalDate.of(2026, 11, 2),
                        myMission = "운동 1시간",
                        friendMission = "책 30페이지",
                        betType = BetType.POINT,
                        betContent = null,
                        betPoint = 1L,
                        myResult = Outcome.BOTH_LOSE,
                        participantCount = 3,
                        myNetTransfer = 0L,
                    ),
                ),
                nextChallengeId = null,
                isPageEnd = true,
            ),
        )
        val data = dataOf(response)
        assertKeys(setOf("challenges", "nextChallengeId", "isPageEnd"), data, "FriendChallengesData")
        assertTrue(data.path("nextChallengeId").isNull)
        assertEquals(true, data.path("isPageEnd").asBoolean(false))

        val card = data.path("challenges").first()
        assertKeys(
            setOf(
                "challengeId", "challengeDate", "myMission", "friendMission", "betType", "betContent", "betPoint",
                "myResult", "participantCount", "myNetTransfer",
            ),
            card,
            "FriendChallengeDto",
        )
        assertEquals("2026-11-02", card.path("challengeDate").asText())
        // 🔴 BOTH_LOSE 는 LOSE 로 접히지 않는다 — 카드 pill 이 따로 그린다.
        assertEquals("BOTH_LOSE", card.path("myResult").asText())
    }

    private fun detailData() = ChallengeDetailData(
        challengeId = 7L,
        status = ChallengeStatus.IN_PROGRESS,
        challengeDate = "2026-08-03",
        deadline = LocalDateTime.of(2026, 8, 4, 0, 0),
        betType = BetType.TEXT,
        betContent = "커피 사기",
        betPoint = null,
        pot = null,
        // 2명 — 본문에 규칙 문장이 없다. null 이어도 키는 남는다(아래 null 테스트).
        ruleSentence = null,
        // TEXT — 정산 문장 없음(P15).
        settlementSentence = null,
        canStartNow = false,
        participants = listOf(participantDto()),
        contract = ContractDto(content = "본문", isFinalized = true),
        // point-ledger §6 — TEXT 판은 빈 배열(null 아님).
        myTransfers = emptyList(),
    )
}
