package com.lwg.challenge.controller.friend

import com.lwg.challenge.controller.challenge.dto.wirePoint
import com.lwg.challenge.controller.challenge.dto.wireContent
import com.lwg.challenge.controller.friend.dto.FriendChallengeDto
import com.lwg.challenge.controller.friend.dto.FriendChallengesData
import com.lwg.challenge.controller.friend.dto.FriendChallengesResponse
import com.lwg.challenge.controller.friend.dto.FriendOngoingDto
import com.lwg.challenge.controller.friend.dto.FriendProfileDto
import com.lwg.challenge.controller.friend.dto.FriendRecordData
import com.lwg.challenge.controller.friend.dto.FriendRecordResponse
import com.lwg.challenge.controller.friend.dto.FriendScoreDto
import com.lwg.challenge.domain.common.exception.OneButtonDialogException
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.domain.common.exception.UnauthorizedException
import com.lwg.challenge.service.friendrecord.FriendChallengePage
import com.lwg.challenge.service.friendrecord.FriendChallengeView
import com.lwg.challenge.service.friendrecord.FriendOngoingView
import com.lwg.challenge.service.friendrecord.FriendRecordService
import com.lwg.challenge.service.friendrecord.FriendRecordSummary
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 친구와의 전적 — `GET /api/v1/friends/{friendId}/record` · `/challenges` (friend-record).
 *
 * [FriendController] 에 얹지 않았다 — 저쪽은 친구 **관계**(요청·수락·목록)이고 이쪽은 그 친구와의
 * **챌린지 기록**이라 흔들리는 이유가 다르다.
 *
 * ## 경로 충돌
 *
 * `/friends/requests/received` 등 리터럴 경로는 Spring 이 변수 경로보다 우선한다. `/friends/{friendId}/record`
 * 와 겹치는 리터럴은 없다.
 *
 * ## 🔴 `friendId`·쿼리 파라미터를 `String` 으로 받는다
 *
 * `Long` 으로 선언하면 형식 오류가 `MethodArgumentTypeMismatchException` → HTTP 500 이 된다
 * (`ChallengeHistoryController.parseMonth` KDoc 과 같은 이유). path 의 숫자 아닌 값은 **없는 친구와 같은
 * 705 문구**로 — 존재 여부를 새지 않는다는 접근 규칙의 한 경우다(계약 §접근 규칙).
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Friend", description = "친구와의 전적")
class FriendRecordController(
    private val friendRecordService: FriendRecordService,
) {

    @GetMapping("/friends/{friendId}/record")
    @Operation(
        summary = "친구와의 전적 — 스코어 + 진행 중",
        description = "이 친구와의 COMPLETED 챌린지 스코어 4값(myWins/friendWins/draws/bothLose, 서버 확정)과 " +
            "진행 중(PENDING 마감 미경과 + IN_PROGRESS, deadline 오름차순) 챌린지를 반환한다. " +
            "🔴 스코어 4값의 합은 `/friends/{friendId}/challenges` 목록의 전체 건수와 같다. " +
            "친구가 아니거나 없거나 ACTIVE 가 아니면 모두 HTTP 200 + code=705 `친구를 찾을 수 없어요`.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun getRecord(
        @Parameter(description = "친구의 user id", example = "42")
        @PathVariable("friendId") friendId: String,
    ): FriendRecordResponse {
        val summary: FriendRecordSummary = friendRecordService.getRecord(currentUserId(), parseFriendId(friendId))
        return FriendRecordResponse(data = summary.toDto())
    }

    @GetMapping("/friends/{friendId}/challenges")
    @Operation(
        summary = "친구와의 지난 챌린지 — 커서 목록",
        description = "이 친구와의 COMPLETED 챌린지를 **id 내림차순** 커서 페이지네이션으로 반환한다 (ADR-0012/0014). " +
            "`nextChallengeId` 를 생략하면 첫 페이지이고, 응답의 `nextChallengeId` 를 다음 요청에 **그대로** 실으면 된다 — " +
            "값은 **다음 페이지 첫 항목의 id** 이고 다음 요청은 그 id 를 **포함해** 이하부터 온다. " +
            "**멈출지는 `isPageEnd` 로 판단한다** (`isPageEnd == (nextChallengeId == null)`). " +
            "`challengeDate` 는 표시용이며 정렬 키가 아니다. " +
            "`size` 는 1~50, 범위 밖·숫자 아님은 깎지 않고 code=700. 접근 규칙 위반은 code=705.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun getChallenges(
        @Parameter(description = "친구의 user id", example = "42")
        @PathVariable("friendId") friendId: String,
        @Parameter(
            description = "직전 응답의 `nextChallengeId` 를 그대로. 이 id 를 **포함해** 그 이하부터 온다. " +
                "생략하거나 빈 문자열이면 첫 페이지. 숫자가 아니면 HTTP 200 + code=700.",
            example = "12",
        )
        @RequestParam(name = "nextChallengeId", required = false) nextChallengeId: String?,
        @Parameter(
            // 어노테이션 인자는 컴파일 타임 상수만 허용되므로 DEFAULT_SIZE 를 끼워 넣지 않는다.
            description = "한 번에 받을 개수 (1~50). 생략하면 20. 범위 밖이거나 숫자가 아니면 HTTP 200 + code=700.",
            example = "20",
        )
        @RequestParam(name = "size", required = false) size: String?,
    ): FriendChallengesResponse {
        val page: FriendChallengePage = friendRecordService.getChallenges(
            me = currentUserId(),
            friendId = parseFriendId(friendId),
            nextChallengeId = parseNextChallengeId(nextChallengeId),
            size = parseSize(size),
        )
        return FriendChallengesResponse(
            data = FriendChallengesData(
                challenges = page.challenges.map { it.toDto() },
                nextChallengeId = page.nextChallengeId,
                isPageEnd = page.isPageEnd,
            ),
        )
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun parseFriendId(raw: String): Long =
        raw.trim().toLongOrNull() ?: throw OneButtonDialogException(FriendRecordService.MSG_FRIEND_NOT_FOUND)

    /** `NotificationController.parseNextNotificationId` 와 같은 규칙·문구. */
    private fun parseNextChallengeId(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.toLongOrNull() ?: throw SnackbarException("목록 위치가 올바르지 않아요")
    }

    /** `NotificationController.parseSize` 와 같은 규칙·문구 — clamp 하지 않고 거부한다. */
    private fun parseSize(raw: String?): Int {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return DEFAULT_SIZE
        val parsed = trimmed.toIntOrNull() ?: throw SnackbarException(INVALID_SIZE_MESSAGE)
        if (parsed < MIN_SIZE || parsed > MAX_SIZE) {
            throw SnackbarException(INVALID_SIZE_MESSAGE)
        }
        return parsed
    }

    private fun currentUserId(): Long {
        val auth = SecurityContextHolder.getContext().authentication
            ?: throw UnauthorizedException("인증이 필요합니다")
        val principal = auth.principal
        return when (principal) {
            is Long -> principal
            is Number -> principal.toLong()
            is String -> principal.toLongOrNull()
                ?: throw UnauthorizedException("인증 정보가 올바르지 않습니다")
            else -> throw UnauthorizedException("인증 정보가 올바르지 않습니다")
        }
    }

    private fun FriendRecordSummary.toDto(): FriendRecordData = FriendRecordData(
        friend = FriendProfileDto(
            userId = friend.userId,
            nickname = friend.nickname,
            profileImageUrl = friend.profileImageUrl,
        ),
        score = FriendScoreDto(
            myWins = score.myWins,
            friendWins = score.friendWins,
            draws = score.draws,
            bothLose = score.bothLose,
        ),
        ongoing = ongoing.map { it.toDto() },
    )

    private fun FriendOngoingView.toDto(): FriendOngoingDto = FriendOngoingDto(
        challengeId = challengeId,
        status = status,
        sentByMe = sentByMe,
        myResponse = myResponse,
        deadline = deadline,
        myMission = myMission,
        friendMission = friendMission,
        betType = bet.type,
        betContent = bet.wireContent,
        betPoint = bet.wirePoint,
        participantCount = participantCount,
    )

    private fun FriendChallengeView.toDto(): FriendChallengeDto = FriendChallengeDto(
        challengeId = challengeId,
        challengeDate = challengeDate,
        myMission = myMission,
        friendMission = friendMission,
        betType = bet.type,
        betContent = bet.wireContent,
        betPoint = bet.wirePoint,
        // 그 친구와의 쌍 결과(G6) — 서비스가 정했다.
        myResult = myResult,
        participantCount = participantCount,
        myNetTransfer = myNetTransfer,
    )

    companion object {
        private const val DEFAULT_SIZE = 20
        private const val MIN_SIZE = 1
        private const val MAX_SIZE = 50
        private const val INVALID_SIZE_MESSAGE = "한 번에 받을 개수가 올바르지 않아요"
    }
}
