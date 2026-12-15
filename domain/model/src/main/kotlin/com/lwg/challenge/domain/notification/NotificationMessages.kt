package com.lwg.challenge.domain.notification

/**
 * 푸시 알림 문구 (계약 §3 문구 표).
 *
 * ## 문구 확정 상태 — 이 파일이 유일한 문구 출처다
 *
 * | 타입 | 상태 |
 * |---|---|
 * | `CHALLENGE_REQUEST` | ✅ **사용자 확정 (2026-08-07)** — 격식체 |
 * | `CHALLENGE_ACCEPTED` / `CHALLENGE_REJECTED` | 🟡 **초안값** — 디자인 확인 후 바뀔 수 있다 |
 * | `OPPONENT_VERIFIED` | 🟡 **초안값 (2026-08-14 추가)** — challenge-verification T-B4 |
 * | `CHALLENGE_FORFEITED` | 🟡 **초안값 (2026-09-05 추가)** — challenge-forfeit T-B4 |
 * | 그룹 변형([GroupNotice]) · `CHALLENGE_STARTED` | 🟡 **초안값 (2026-11-18 추가)** — group-challenge 계약 §15. 2명 문구는 그대로다 |
 *
 * ⚠️ **지금 네 종의 톤이 갈려 있다. 단 갈린 축은 `title` 이지 존댓말/반말이 아니다.**
 * `body` 는 **넷 다 합니다체**다 (`~하시렵니까?` / `~수락했습니다` / `~도망쳤습니다` / `~올렸습니다`).
 * 갈리는 것은 제목이다 — `영혼의 맹세`(제품 개념명) / `계약 완료.`(평서 단정) / `ㅠㅠ`(구어) /
 * `증거 도착`(사실 통보).
 * `CHALLENGE_REQUEST` 는 제품 개념명을 제목으로 쓰는 계약 제안이라 격식체가 의도된 것이고,
 * 나머지 셋은 아직 초안이다.
 *
 * 🔴 **이 표가 한때 나머지 둘을 "반말" 이라고 적었다. 사실이 아니었다** — `e76c64c` 가 문자열을
 * 존댓말로 교체하면서 상태 표기를 함께 고치지 못한 흔적이다. **톤을 확정할 사람이 이 표를 보고
 * 판단하므로, 표가 현재 톤을 잘못 말하면 판단 자체가 틀어진다.**
 * **나머지 셋도 확정할 때 톤을 맞출지 갈라둘지 함께 정해야 한다** — 지금 상태를 "일관성 결함"으로
 * 보고 임의로 통일하지 마라. 확정분을 초안에 맞추는 방향은 특히 안 된다.
 *
 * **그래서 문자열을 코드 곳곳에 흩지 않고 여기 모았다.** 문구가 확정되면 이 파일만 고치면 되고,
 * 나중에 흩어진 문자열을 찾아다닐 일이 없다. 🔴 **새 알림 타입을 추가할 때도 문구는 반드시 여기에
 * 둬라** — 리스너나 서비스에 직접 문자열을 쓰면 그 순간 이 규약이 깨진다.
 *
 * ## 저장 값과 발송 값이 같다
 *
 * `notifications.title`/`body` 에 **여기서 만든 문구를 그대로 박제**한다. 계약 오픈 이슈 2
 * ("박제 vs 목록 화면에서 재조립")에서 박제를 택했고, 근거는 **푸시로 이미 나간 문구와 목록에
 * 보이는 문구가 다르면 그게 버그로 보인다**는 것이다.
 *
 * ⚠️ 대가: 문구를 바꿔도 **과거 알림은 옛 문구 그대로 남는다.** 그게 오히려 "그때 이렇게 왔었다"에
 * 부합한다고 봤다.
 *
 * 🔴 **이 문단은 한때 *"목록 화면이 아직 없어 재조립 쪽 요구사항이 존재하지 않는다"* 를 첫 번째
 * 근거로 들었다. 그 전제는 죽었다** — `notification-list` 가 개통했다(2026-09-01).
 * 남은 근거만으로도 박제는 그대로 옳아서 **결론은 바뀌지 않았다.**
 * (2026-09-05 challenge-forfeit 중 forfeit-mobile 문의로 발견·정정.)
 *
 * ## 🔴 [Message.title] 은 **푸시에서만 쓰인다** — 목록 화면은 그리지 않는다
 *
 * `GET /notifications` 응답에 **`title` 필드가 없다.** 컬럼도 값도 그대로 있지만 wire 에만
 * 없는 **의도적 부재**다 (design §3.3 — 알림 카드는 `body` 단독 1행).
 * 이유: 여기 있는 제목들(`영혼의 맹세` / `계약 완료.` / `ㅠㅠ` / `증거 도착` / `계약 파기.`)은
 * **푸시 헤드라인으로 설계된 문구**라 트레이에서 본문과 함께 뜰 때 성립하고, 목록에 한 줄로
 * 놓이면 무슨 일인지 말하지 못한다.
 *
 * 🔴 **그러니 새 문구를 정할 때 제목이 목록에 보일 거라고 가정하지 마라.** 사용자가 목록에서
 * 읽는 것은 [Message.body] 뿐이고, **본문 혼자서 무슨 일인지 말해야 한다.**
 * (`NotificationListResponse` / `NotificationControllerTest` KDoc 에 부재 근거와 고정 테스트가 있다.)
 */
object NotificationMessages {

    /** 알림 하나의 제목 + 본문. */
    data class Message(val title: String, val body: String)

    /**
     * [type] 과 상대 닉네임으로 문구를 만든다.
     *
     * @param actorNickname 알림을 유발한 상대의 닉네임. 조회 실패 시 [UNKNOWN_NICKNAME] 로 들어온다.
     * @return 이번 범위 밖 타입이면 null — **발송하지 않는다.** 빈 문자열이나 임시 문구를 만들어
     *         내보내면 사용자에게 깨진 알림이 가므로, 문구가 없으면 아예 보내지 않는 쪽이 맞다.
     */
    /**
     * 그룹(3명 이상) 챌린지의 문구 변형 (group-challenge 계약 §15). **null = 2명 문구**(현행 바이트 그대로).
     *
     * 타입은 그대로 두고 문구만 가르는 이유: 앱의 푸시 매핑·딥링크가 타입 단위라 타입을 늘리면 앱 배선이 같이
     * 늘어난다. 새 타입은 행동 자체가 새로운 "지금 시작"([NotificationType.CHALLENGE_STARTED]) 하나뿐이다.
     */
    sealed interface GroupNotice {
        /** [NotificationType.CHALLENGE_REQUEST] — [size] = 나 포함 인원. */
        data class Invited(val size: Int) : GroupNotice

        /** [NotificationType.CHALLENGE_ACCEPTED] — 서명했고 아직 대기자가 있다. */
        data object SignedWaiting : GroupNotice

        /** [NotificationType.CHALLENGE_ACCEPTED] / [NotificationType.CHALLENGE_REJECTED] — 이 응답으로 [size] 명이 시작했다. */
        data class ResponseStarted(val size: Int) : GroupNotice

        /** [NotificationType.CHALLENGE_REJECTED] — `CANCEL_ALL` 이라 이 거절로 파기됐다. */
        data object RejectedCanceled : GroupNotice

        /** [NotificationType.CHALLENGE_STARTED] — 받는 사람은 [size] 명 안에 든다. */
        data class StartedJoined(val size: Int) : GroupNotice

        /** [NotificationType.CHALLENGE_STARTED] — 받는 사람은 응답하지 않아 빠졌다. */
        data object StartedExcluded : GroupNotice
    }

    /**
     * @param group 그룹 변형. null 이면 2명 문구. 타입과 맞지 않는 변형은 호출부 버그라 던진다.
     */
    fun of(type: NotificationType, actorNickname: String, group: GroupNotice?): Message? =
        if (group == null) ofPair(type, actorNickname) else ofGroup(type, actorNickname, group)

    private fun ofGroup(type: NotificationType, actor: String, group: GroupNotice): Message = when {
        type == NotificationType.CHALLENGE_REQUEST && group is GroupNotice.Invited ->
            Message(title = "영혼의 맹세", body = "${actor}님이 ${group.size}명의 계약에 초대했습니다")
        type == NotificationType.CHALLENGE_ACCEPTED && group == GroupNotice.SignedWaiting ->
            Message(title = "서명 도착", body = "${actor}님이 서명했습니다")
        type == NotificationType.CHALLENGE_ACCEPTED && group is GroupNotice.ResponseStarted ->
            Message(title = "계약 완료.", body = "${actor}님이 서명해 ${group.size}명의 맹세가 시작됐습니다")
        type == NotificationType.CHALLENGE_REJECTED && group == GroupNotice.RejectedCanceled ->
            Message(title = "ㅠㅠ", body = "${actor}님이 도망쳐 맹세가 깨졌습니다")
        type == NotificationType.CHALLENGE_REJECTED && group is GroupNotice.ResponseStarted ->
            Message(title = "계약 완료.", body = "${actor}님이 빠지고 ${group.size}명의 맹세가 시작됐습니다")
        type == NotificationType.CHALLENGE_STARTED && group is GroupNotice.StartedJoined ->
            Message(title = "계약 완료.", body = "${actor}님이 ${group.size}명으로 맹세를 시작했습니다")
        type == NotificationType.CHALLENGE_STARTED && group == GroupNotice.StartedExcluded ->
            Message(title = "늦었다.", body = "응답하지 않아 ${actor}님의 맹세에서 빠졌습니다")
        else -> error("알림 타입과 그룹 변형이 맞지 않는다: $type / $group")
    }

    private fun ofPair(type: NotificationType, actorNickname: String): Message? = when (type) {
        // ✅ **사용자 확정 (2026-08-07).** 아래 두 종과 톤이 다른 것은 의도다 —
        //    제목이 제품 개념명("영혼의 맹세")이고 본문이 계약 제안이라 격식체를 쓴다.
        //    `soul-oath` 계약서 본문이 격식체인 것과 같은 결이다
        //    ("화면은 앱이 나에게 말을 거는 것이고, 계약서는 문서다").
        NotificationType.CHALLENGE_REQUEST -> Message(
            title = "영혼의 맹세",
            body = "${actorNickname}과 계약을 하시렵니까?",
        )
        NotificationType.CHALLENGE_ACCEPTED -> Message(
            title = "계약 완료.",
            body = "${actorNickname}님이 수락했습니다",
        )

        NotificationType.CHALLENGE_REJECTED -> Message(
            title = "ㅠㅠ",
            body = "${actorNickname}님이 도망쳤습니다",
        )

        // 🟡 **초안값 (challenge-verification T-B4, 2026-08-14).** 사용자 확정 대상이다.
        //
        // 🔴 위 세 종에 톤을 맞추지 않았다. KDoc 이 "임의로 통일하지 마라, 확정분을 초안에 맞추는
        //    방향은 특히 안 된다" 고 명시하므로, 제목은 이 알림이 알리는 사실 그대로 뒀다.
        //    (`body` 만 나머지와 같은 합니다체다 — 그건 원래 넷이 공통이던 축이다.)
        //
        // ⚠️ **이 한 줄이 발송 스위치다.** push-fcm 계약 §0.6.1 이 "문구 추가 = 발송 개시" 로
        //    규정했고, 지우면 그 타입의 발송이 즉시 멈춘다(dispatcher 가 null 을 보고 건너뛴다).
        //    2026-08-14 에 절차를 밟고 열었다 — verif-mobile 이 `PushEvent.OpponentVerified` 와
        //    딥링크(`Route.Challenge.Detail`)를 반영하고 회신한 뒤에 넣었다.
        //    **다음에 새 타입을 열 때도 같은 순서를 지켜라. 여기 먼저 쓰면 구버전 앱에서
        //    "눌러도 아무 데도 안 가는" 조용한 실패가 난다.**
        NotificationType.OPPONENT_VERIFIED -> Message(
            title = "증거 도착",
            body = "${actorNickname}님이 인증 사진을 올렸습니다",
        )

        // 🟡 **초안값 (challenge-forfeit T-B4, 2026-09-05).** 사용자 확정 대상이다.
        //
        // ⚠️ **이 한 줄이 발송 스위치다.** 절차를 밟고 열었다 — forfeit-mobile 이
        //    `PushEvent.ChallengeForfeited` + 딥링크(`Route.Challenge.Detail`) + 목록 비탭
        //    배선을 마치고 **숫자와 함께 회신한 뒤**에 넣었다 (`:core:push` 28/28 A·i,
        //    `:feature:notification` 43/43 A·i). `OPPONENT_VERIFIED` 가 2026-08-14 에 밟은
        //    순서와 같다. **다음 타입도 같은 순서를 지켜라** — 먼저 쓰면 구버전 앱에서
        //    "눌러도 아무 데도 안 가는" 조용한 실패가 난다.
        //
        // 🔑 제목이 `계약 파기.` 인 것은 의도다. 기존 4종이 `영혼의 맹세` / `계약 완료.` /
        //    `ㅠㅠ` / `증거 도착` 으로 **계약 은유 + 짧은 단정** 톤을 쓰고, 기권은 그 은유에서
        //    계약을 깨는 행위다. `계약 완료.` 와 마침표까지 짝을 이룬다.
        //
        // 🔴 본문의 `님이` 는 **의도적으로 넣었다.** 4종 중 `CHALLENGE_REQUEST` 하나만 `님` 이
        //    빠져 `"민수과"` 조사 결함이 나 있고 백로그에 올라 있다. **그 실수를 새 문구에
        //    복제하지 않는다.** (`님이 기권했습니다` 는 받침 유무와 무관하게 성립한다.)
        NotificationType.CHALLENGE_FORFEITED -> Message(
            title = "계약 파기.",
            body = "${actorNickname}님이 기권했습니다",
        )

        // 🔴 아래 4종은 선행 feature 가 없어 트리거 자체가 존재하지 않는다.
        // 각 feature 가 붙을 때 문구를 여기에 추가하면 배관은 그대로 재사용된다.
        // 2명 챌린지에는 "지금 시작" 이 없다 — 이 타입은 항상 [GroupNotice] 와 함께 온다.
        NotificationType.CHALLENGE_STARTED,
        // 정산 2종은 금액이 문구에 들어가 [ofSettlement] 로만 만든다 — 이 함수로는 null(발송 안 함).
        NotificationType.SETTLEMENT_SENT,
        NotificationType.SETTLEMENT_CONFIRMED,
        NotificationType.REMIND,
        NotificationType.RESULT,
        NotificationType.TAUNT,
        NotificationType.FRIEND_REQUEST,
        -> null
    }

    /**
     * 정산 알림 문구 (point-ledger 계약 §8). 🟡 **초안값 (2026-12-14 추가)** — 본문은 계약 §8 초안 그대로, 제목은 backend 초안.
     *
     * 1:1 문구 함수([ofPair])와 나눈 이유: 금액이 문구에 들어간다. 🔴 그룹 문구([ofGroup])는 사용자 확인 대기라 건드리지 않는다.
     * 금액 표기는 장부 단위 **원**(`30,000원`, design 표기 규칙).
     *
     * @param actorNickname 보낸 사람(SENT) / 받은 사람(CONFIRMED)의 닉네임
     * @param amount 보냈어요 금액 / 확정 금액(1 이상)
     * @throws IllegalArgumentException 정산 타입이 아니면 — 호출부 버그
     */
    fun ofSettlement(type: NotificationType, actorNickname: String, amount: Long): Message {
        val won = String.format(java.util.Locale.ROOT, "%,d원", amount)
        return when (type) {
            NotificationType.SETTLEMENT_SENT -> Message(
                title = "정산 확인",
                body = "${actorNickname}님이 ${won}을 보냈대요. 확인해 주세요",
            )
            NotificationType.SETTLEMENT_CONFIRMED -> Message(
                title = "정산 완료",
                body = "${actorNickname}님이 ${won}을 받았어요",
            )
            else -> throw IllegalArgumentException("정산 알림 타입이 아니다: $type")
        }
    }

    /** 닉네임 조회에 실패했을 때 쓰는 대체 문자열. `ChallengeCommandService` 와 같은 값이다. */
    const val UNKNOWN_NICKNAME = "(알 수 없음)"
}
