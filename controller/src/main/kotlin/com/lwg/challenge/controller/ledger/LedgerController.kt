package com.lwg.challenge.controller.ledger

import com.lwg.challenge.controller.ledger.dto.ConfirmSettlementBody
import com.lwg.challenge.controller.ledger.dto.FriendLedgerData
import com.lwg.challenge.controller.ledger.dto.FriendLedgerResponse
import com.lwg.challenge.controller.ledger.dto.LedgerChallengeDto
import com.lwg.challenge.controller.ledger.dto.LedgerEntryDto
import com.lwg.challenge.controller.ledger.dto.LedgerFriendDto
import com.lwg.challenge.controller.ledger.dto.LedgerItemDto
import com.lwg.challenge.controller.ledger.dto.LedgerListData
import com.lwg.challenge.controller.ledger.dto.LedgerListResponse
import com.lwg.challenge.controller.ledger.dto.SettlementConfirmData
import com.lwg.challenge.controller.ledger.dto.SettlementConfirmResponse
import com.lwg.challenge.controller.ledger.dto.SettlementSentData
import com.lwg.challenge.controller.ledger.dto.SettlementSentResponse
import com.lwg.challenge.domain.common.exception.SnackbarException
import com.lwg.challenge.domain.common.exception.UnauthorizedException
import com.lwg.challenge.service.ledger.LedgerPersonView
import com.lwg.challenge.service.ledger.LedgerService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 포인트 장부·정산 (point-ledger 계약 §1~§4). 금액은 전부 서버 계산값이고, 장부의 원본은 원장이다.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Ledger", description = "친구 간 포인트 장부·정산")
class LedgerController(
    private val ledgerService: LedgerService,
) {

    @GetMapping("/ledger")
    @Operation(
        summary = "친구별 장부 목록 (계약 §1)",
        description = "balance ≠ 0 인 친구만(양수 받을 돈 / 음수 줄 돈). 정렬: 할 일 있는 줄(받을 쪽 = 상대의 미확정 보냈어요 있음, " +
            "줄 쪽 = 아직 보냈어요 안 함) → |balance| 큰 순 → userId 오름차순. 페이지 없음. 친구 관계가 끊겨도 장부가 남으면 나온다.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun list(): LedgerListResponse {
        val view = ledgerService.list(currentUserId())
        return LedgerListResponse(
            data = LedgerListData(
                receivableTotal = view.receivableTotal,
                payableTotal = view.payableTotal,
                items = view.items.map {
                    LedgerItemDto(
                        friend = it.friend.toDto(),
                        balance = it.ledger.balance,
                        sentAmount = it.ledger.sentAmount,
                        sentAt = it.ledger.sentAt,
                        confirmAmount = it.ledger.confirmAmount,
                        remainingAfterConfirm = it.ledger.remainingAfterConfirm,
                        pointsAfterConfirm = it.ledger.pointsAfterConfirm,
                    )
                },
            ),
        )
    }

    @GetMapping("/friends/{friendId}/ledger")
    @Operation(
        summary = "친구별 장부 + 내역 (계약 §2)",
        description = "이 친구가 상대방인 내 원장 행을 ledgerEntryId DESC 커서로(ADR-0014). nextLedgerEntryId 생략 = 첫 페이지, " +
            "응답의 nextLedgerEntryId 를 그대로 실으면 그 id 를 포함해 이하부터 온다. isPageEnd == (nextLedgerEntryId == null). " +
            "size 1~50(기본 20). 장부가 없는 상대는 빈 장부 200. 나 자신·없는 사용자 → 700 `상대를 찾을 수 없어요`.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun friendLedger(
        @Parameter(description = "상대 user id", example = "43") @PathVariable("friendId") friendId: String,
        @Parameter(description = "직전 응답의 nextLedgerEntryId 그대로(포함 경계)", example = "860")
        @RequestParam(name = "nextLedgerEntryId", required = false) nextLedgerEntryId: String?,
        @Parameter(description = "1~50, 생략하면 20", example = "20")
        @RequestParam(name = "size", required = false) size: String?,
    ): FriendLedgerResponse {
        val page = ledgerService.friendLedger(
            me = currentUserId(),
            friendId = parseFriendId(friendId),
            nextLedgerEntryId = parseCursor(nextLedgerEntryId),
            size = parseSize(size),
        )
        val ledger = page.ledger
        return FriendLedgerResponse(
            data = FriendLedgerData(
                friend = page.friend.toDto(),
                balance = ledger.balance,
                sentAmount = ledger.sentAmount,
                sentAt = ledger.sentAt,
                confirmAmount = ledger.confirmAmount,
                remainingAfterConfirm = ledger.remainingAfterConfirm,
                pointsAfterConfirm = ledger.pointsAfterConfirm,
                entries = page.entries.map { e ->
                    LedgerEntryDto(
                        ledgerEntryId = e.ledgerEntryId,
                        type = e.type,
                        amount = e.amount,
                        createdAt = e.createdAt,
                        challenge = e.challenge?.let {
                            LedgerChallengeDto(
                                challengeId = it.challengeId,
                                title = it.title,
                                challengeDate = it.challengeDate,
                                betPoint = it.betPoint,
                                myOutcome = it.myOutcome,
                            )
                        },
                    )
                },
                nextLedgerEntryId = page.nextLedgerEntryId,
                isPageEnd = page.isPageEnd,
            ),
        )
    }

    @PostMapping("/friends/{friendId}/settlement/sent")
    @Operation(
        summary = "보냈어요 (계약 §3)",
        description = "줄 돈이 있는 쪽만. 그 시점 줄 돈 전액(|balance|)을 기록하고 상대에게 SETTLEMENT_SENT. 요청 본문 없음. " +
            "이미 미확정 보냈어요가 있으면 같은 금액 → 200 그대로·알림 없음 / 금액이 바뀌었으면 덮어쓰고 재알림. " +
            "줄 돈 없음 → 700 `보낼 돈이 없어요`.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun markSent(
        @Parameter(description = "상대 user id", example = "42") @PathVariable("friendId") friendId: String,
    ): SettlementSentResponse {
        val v = ledgerService.markSent(currentUserId(), parseFriendId(friendId))
        return SettlementSentResponse(data = SettlementSentData(balance = v.balance, sentAmount = v.sentAmount, sentAt = v.sentAt))
    }

    @PostMapping("/friends/{friendId}/settlement/confirm")
    @Operation(
        summary = "받았어요 (계약 §4)",
        description = "받을 돈이 있는 쪽만. expectedAmount = §1·§2 의 confirmAmount 그대로. 서버 금액(L8·L9)과 다르면 705 " +
            "`금액이 바뀌었어요. 다시 확인해 주세요`(앱은 §2 재조회). 받을 돈 없음 → 700 `받을 돈이 없어요`, expectedAmount 없음·1 미만 → 700. " +
            "성공 → 원장 SETTLE 두 줄 + 양쪽 포인트 원복(L10) + 상대에게 SETTLEMENT_CONFIRMED. 응답은 확정 뒤 상태. " +
            "받는 사람 잔액이 음수가 되어도 확정한다(L19) — 음수인 동안 포인트 판 불가.",
    )
    @SecurityRequirement(name = "bearerAuth")
    fun confirm(
        @Parameter(description = "상대 user id", example = "43") @PathVariable("friendId") friendId: String,
        @RequestBody(required = false) body: ConfirmSettlementBody?,
    ): SettlementConfirmResponse {
        val v = ledgerService.confirm(currentUserId(), parseFriendId(friendId), body?.expectedAmount)
        return SettlementConfirmResponse(
            data = SettlementConfirmData(
                settledAmount = v.settledAmount,
                balance = v.balance,
                sentAmount = null,
                sentAt = null,
                confirmAmount = v.confirmAmount,
                pointsAfterConfirm = v.pointsAfterConfirm,
            ),
        )
    }

    // ─── helpers ─────────────────────────────────────────────────

    private fun LedgerPersonView.toDto() = LedgerFriendDto(userId = userId, nickname = nickname, profileImageUrl = profileImageUrl)

    private fun parseFriendId(raw: String): Long =
        raw.trim().toLongOrNull() ?: throw SnackbarException(LedgerService.MSG_COUNTERPARTY_NOT_FOUND)

    /** `FriendRecordController.parseNextChallengeId` 와 같은 규칙·문구. */
    private fun parseCursor(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.toLongOrNull() ?: throw SnackbarException(MSG_INVALID_CURSOR)
    }

    /** `FriendRecordController.parseSize` 와 같은 규칙·문구 — clamp 하지 않고 거부한다. */
    private fun parseSize(raw: String?): Int {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return DEFAULT_SIZE
        val parsed = trimmed.toIntOrNull() ?: throw SnackbarException(MSG_INVALID_SIZE)
        if (parsed < MIN_SIZE || parsed > MAX_SIZE) throw SnackbarException(MSG_INVALID_SIZE)
        return parsed
    }

    private fun currentUserId(): Long {
        val auth = SecurityContextHolder.getContext().authentication
            ?: throw UnauthorizedException("인증이 필요합니다")
        return when (val principal = auth.principal) {
            is Long -> principal
            is Number -> principal.toLong()
            is String -> principal.toLongOrNull() ?: throw UnauthorizedException("인증 정보가 올바르지 않습니다")
            else -> throw UnauthorizedException("인증 정보가 올바르지 않습니다")
        }
    }

    companion object {
        const val DEFAULT_SIZE = 20
        const val MIN_SIZE = 1
        const val MAX_SIZE = 50
        const val MSG_INVALID_CURSOR = "목록 위치가 올바르지 않아요"
        const val MSG_INVALID_SIZE = "한 번에 받을 개수가 올바르지 않아요"
    }
}
