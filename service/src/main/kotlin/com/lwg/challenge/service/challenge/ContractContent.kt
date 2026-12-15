package com.lwg.challenge.service.challenge

import com.lwg.challenge.domain.challenge.Bet
import com.lwg.challenge.domain.challenge.Challenge
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 계약서 본문 템플릿 (soul-oath).
 *
 * **사용자 커스터마이즈는 비범위** — 서버가 정해진 문구로 채운다(spec).
 *
 * ## 🔴 언제 렌더하고 언제 굳는가 — **응답마다 렌더하고, 시작하면 굳는다**
 *
 * ```
 * 신청            → 초대받은 사람 미션 = "(수락 시 기재)"
 * 응답(수락·거절)  → 서명한 사람 미션이 채워지고, 거절한 사람이 빠진다 (그룹)
 * 시작            → 최종 렌더, is_finalized = true
 * 그 이후         → 절대 다시 렌더하지 않는다
 * ```
 *
 * 1:1 은 수락 = 시작이라 지금처럼 **두 번**(신청·수락) 렌더된다.
 *
 * 신청 시점에 한 번만 굳히면 **상대 미션 자리가 영구히 `(수락 시 기재)` 로 남는다** —
 * 상대 미션은 수락 시점에야 정해지기 때문이다. 계약서의 존재 이유가 "양측의 약속" 인데
 * **한쪽이 비어 있는 문서가 완성본으로 남는다.**
 *
 * **박제 원칙과 충돌하지 않는다.** 박제의 취지는 *"나중에 템플릿을 바꿔도 이미 맺은 맹세가
 * 소급해 바뀌면 안 된다"* 이지 *"미완성 스냅샷을 영원히 남기자"* 가 아니다.
 * **박제 대상은 완성된 약속이어야 하고, 약속이 완성되는 시점이 `is_finalized` 다.**
 *
 * 그래서 `is_finalized = true` 이후에는 이 함수가 다시 불리지 않는다. 그 시점 이후로는
 * 템플릿 문구를 바꿔도 **이미 맺어진 계약서 본문은 변하지 않는다.**
 *
 * ## ⚠️ 문구는 소급 수정이 안 된다
 * 본문이 DB 에 박제되므로 한 번 나간 문구는 나중에 고쳐도 **기존 계약서에는 반영되지 않는다.**
 */
object ContractContent {

    private val DATE = DateTimeFormatter.ofPattern("yyyy년 M월 d일")

    /** 상대가 아직 수락하지 않은 구간에 들어가는 자리표시. */
    const val PENDING_MISSION = "(수락 시 기재)"

    /** 본문에 오르는 당사자 1명 — 거절·제외된 사람은 호출부가 뺀다(계약 §2.3). */
    data class Party(val nickname: String, val mission: String?)

    /**
     * 규칙 문장 (design §3.2, G23②). 화면 `ruleSentence` 슬롯도 이 문자열이다.
     *
     * G29 — 거절 규칙은 항상 "남은 사람끼리 진행" 이라 문장도 이것 하나다(`CANCEL_ALL` 문장 폐기).
     */
    const val RULE_CONTINUE = "거절하거나 시작 전까지 응답하지 않은 사람은 빠지고, 남은 사람끼리 맹세를 지킨다."

    /** 정산 문장 (point-bet P15 → point-ledger L4 개정 — 소멸 없음, design §8). `POINT` 에만 들어간다. 기존 계약서 행은 옮기지 않는다(새 계약서부터). */
    const val SETTLEMENT_POINT = "판돈은 이기거나 비긴 사람이 나눠 갖고, 그런 사람이 없으면 기권하지 않은 사람끼리 돌려받는다. 기권하면 건 포인트를 돌려받지 못한다."

    /**
     * 이 챌린지의 계약서에 들어가는 규칙 문장 — **생성 시 3명 이상**이었을 때만 [RULE_CONTINUE]. 2명은 null(본문 바이트 동일).
     * 사람이 빠져 2명이 돼도 서명한 규칙은 남는다(참가자 행은 지워지지 않으므로 생성 시 인원 = 참가자 수).
     *
     * 🔴 본문 렌더([render] 의 `ruleSentence`)와 상세 응답의 `ruleSentence` 가 **둘 다 이 함수**를 쓴다(group-challenge G24) —
     * 앱이 본문을 파싱하거나 문장 사본을 두지 않게, 그리고 두 출처가 갈리지 않게.
     */
    fun ruleSentenceOf(challenge: Challenge): String? = if (challenge.participants.size >= 3) RULE_CONTINUE else null

    /**
     * 내기의 정산 문장 — `POINT` ⟺ [SETTLEMENT_POINT], `TEXT` 면 null (point-bet P15).
     *
     * 🔴 본문 렌더([render] 가 `bet` 으로 부른다)와 상세 응답의 `settlementSentence`([settlementSentenceOf] (challenge))가
     * **둘 다 이 함수**를 쓴다 — [ruleSentenceOf] 와 같은 원칙(G24).
     */
    fun settlementSentenceOf(bet: Bet): String? = when (bet) {
        is Bet.Text -> null
        is Bet.Point -> SETTLEMENT_POINT
    }

    fun settlementSentenceOf(challenge: Challenge): String? = settlementSentenceOf(challenge.bet)

    /**
     * @param parties 본문 순서(신청자 → 초대 순 — 나 기준이 아니다, 문서는 모두에게 같다). 2명 이상.
     *   미션이 **null 이면 아직 수락 전**이라 [PENDING_MISSION] 이 들어간다.
     * @param bet 내기. 본문 내기 행은 [betLineOf] 가 만든다(point-bet 계약 §3.3).
     * @param challengeDate 챌린지 날짜. 마감은 이 날짜의 `24:00` 으로 적는다(아래 "마감 표기" 참조).
     * @param oathDate 머리말의 맹세 날짜 = **신청자가 서명한 날**(`challenges.created_at` 의 날짜).
     *   응답 시 재렌더에도 같은 값을 넘긴다 — 아래 "머리말 날짜" 참조.
     * @param ruleSentence 규칙 문장([ruleSentenceOf]). **null 이면 넣지 않는다** — 생성 시 2명이던 챌린지다. 🔴 2명의
     *   `TEXT` 본문은 group-challenge 이전과 **바이트 동일**해야 한다(`ContractContentTest`).
     *
     * 정산 문장([settlementSentenceOf])은 `bet` 이 `POINT` 일 때만 규칙 문장 바로 다음 줄(없으면 빈 줄 다음 첫 줄),
     * 맺음말 바로 앞에 들어간다(계약 §3.3). `TEXT` 본문은 바이트 동일.
     */
    fun render(
        parties: List<Party>,
        bet: Bet,
        challengeDate: LocalDate,
        oathDate: LocalDate,
        ruleSentence: String?,
    ): String {
        require(parties.size >= 2) { "계약서 당사자는 2명 이상이다: ${parties.size}" }
        val date = challengeDate.format(DATE)
        val signedDate = oathDate.format(DATE)
        val missions = parties.joinToString("\n") { "· ${it.nickname}의 미션: ${it.mission ?: PENDING_MISSION}" }
        val ruleLine = ruleSentence?.let { it + "\n" }.orEmpty()
        val settlementLine = settlementSentenceOf(bet)?.let { it + "\n" }.orEmpty()

        return "영혼의 맹세\n\n" +
            "$signedDate, ${subjectOf(parties.map { it.nickname })}\n" +
            "아래의 약속을 걸고 맹세한다.\n\n" +
            "$missions\n" +
            "· 내기: ${betLineOf(bet)}\n" +
            "· 마감: $date 24:00\n\n" +
            ruleLine +
            settlementLine +
            "서명한 맹세는 무를 수 없다."
    }

    /**
     * 본문 내기 행의 값 (point-bet 계약 §3.3).
     *
     * - `TEXT`: 문구 그대로 — 🔴 point-bet 이전과 **바이트 동일**(`ContractContentTest` 회귀).
     * - `POINT`: `10,000 포인트` — 1인당 금액, 천 단위 쉼표. 🔴 [Locale.US] 고정: JVM 기본 로케일에 따라
     *   구분자가 바뀌면 박제되는 본문이 서버마다 달라진다.
     *
     * 정산 문장은 여기가 아니라 [settlementSentenceOf] 가 만든다(P15).
     */
    private fun betLineOf(bet: Bet): String = when (bet) {
        is Bet.Text -> bet.content
        is Bet.Point -> "%,d 포인트".format(Locale.US, bet.amount)
    }

    /**
     * 머리말 주어. 2명은 `A와 B는`(soul-oath 이래 그대로), 3명 이상은 `A, B, C는` — 나열의 조사를 반복하지 않는다
     * (`A와 B와 C는` 은 문서체로 어색하다). 은/는 은 마지막 이름에만 붙는다.
     */
    private fun subjectOf(names: List<String>): String {
        val last = names.last()
        val head = if (names.size == 2) names[0] + wa(names[0]) + " " else names.dropLast(1).joinToString(", ") + ", "
        return head + last + neun(last)
    }

    // ─── 마감 표기 ───────────────────────────────────────────────
    //
    // 🔴 `deadline` 을 그대로 포맷하지 않고 `challengeDate 24:00` 으로 적는다.
    //
    //   KstDeadlineCalculator:  challengeDate=07-31  →  deadline=08-01 00:00   (같은 순간)
    //   화면(design.md §4.2):   "오늘 자정 / 7/31 24:00"
    //
    // deadline 을 그대로 쓰면 **계약서만 "8월 1일" 이라고 적는다.** 사용자는 "오늘(7/31) 자정" 으로
    // 이해하고 서명했는데 계약서엔 다른 날짜가 있는 것이다 — 같은 순간을 두 날짜로 적는 셈이라
    // "어? 내일 마감이었나?" 가 된다. design 이 화면에서 `24:00` 표기를 택한 이유가 정확히 이거고
    // 계약서도 맞춘다.
    //
    // **값이 아니라 표기만 바뀐다**: deadline 은 항상 `challengeDate + 1일 00:00`
    // (KstDeadlineCalculator.endOfDay) 이므로 `challengeDate 24:00` 과 정확히 같은 순간이다.
    // 그래서 render 가 deadline 을 인자로 받을 필요도 없어졌다.

    // ─── 머리말 날짜 ─────────────────────────────────────────────
    //
    // 🔴 머리말은 **서명한 날**이지 마감 날짜가 아니다 (challenge-deadline-date, 2026-11-16 pm-lead 승인).
    //
    // 마감이 오늘/내일 2지선다이던 때는 challengeDate ≈ 서명일이라 머리말에 challengeDate 를 썼고
    // "맹세 날짜 = 마감 날짜" 가 테스트로 고정돼 있었다. 마감을 3개월 뒤까지 고르게 되자
    // 11/16 에 서명한 계약서가 "2027년 2월 16일, … 맹세한다" 로 **박제됐다**(실기동 실측) —
    // 서명하지 않은 날짜에 맹세했다고 적는 사실 오류이고, 박제라 소급 수정도 안 된다.
    //
    // 오늘 마감이면 oathDate == challengeDate 라 출력이 이전과 바이트 단위로 같다.
    // 수락 시 재렌더도 **수락일이 아니라 생성일**을 쓴다 — 머리말은 맹세가 시작된 날이고,
    // 두 번 렌더하는 사이 날짜가 바뀌면 같은 계약서의 머리말이 렌더마다 달라진다.

    // ─── 조사 ────────────────────────────────────────────────────
    //
    // "와(과)" / "은(는)" 병기는 관공서 양식 문투다. **개인 이름이 들어간 계약서**에 남으면 조잡하고,
    // 기존 템플릿은 조사가 띄어져 나오기까지 했다("도윤 와(과)").
    //
    // 받침 판정: 한글 음절은 U+AC00 부터 `(초성×21 + 중성)×28 + 종성` 순으로 배열되므로
    // `(code - 0xAC00) % 28` 이 종성 인덱스다. 0 이면 받침 없음.

    /**
     * 숫자의 한국어 읽기에 받침이 있는지 (index = 숫자).
     *
     * **숫자는 영문과 다르다 — 읽기가 하나로 정해져 있어 추정이 아니다.**
     * ```
     * 0 영/십/백/천/만   1 일   3 삼   6 육   7 칠   8 팔   → 받침 있음
     * 2 이   4 사   5 오   9 구                            → 받침 없음
     * ```
     * 여러 자리여도 **마지막 자리가 읽기의 끝을 결정한다** (12 → 십`이`, 13 → 십`삼`).
     * `0` 으로 끝나면 십/백/천/만 중 하나로 끝나는데 **전부 받침이 있다.**
     */
    private val DIGIT_HAS_FINAL = booleanArrayOf(
        true, true, false, true, false, false, true, true, true, false,
    )

    /** 마지막 글자에 받침이 있으면 true. **판정 불가면 null** (영문·이모지 등). */
    private fun hasFinalConsonant(name: String): Boolean? {
        val last = name.trimEnd().lastOrNull() ?: return null
        if (last in '가'..'힣') return (last.code - 0xAC00) % 28 != 0
        // 🔴 숫자로 끝나는 닉네임("테스터3", "우건1")이 실제로 흔하다. 한글이 아니라고 기본값으로
        //    떨어뜨리면 "테스터3와" 가 나오는데 `3`=삼 이라 "테스터3과" 가 맞다.
        //    (2026-08-03 mobile-dev 가 실서버 계약서 본문에서 발견.)
        if (last in '0'..'9') return DIGIT_HAS_FINAL[last - '0']
        return null
    }

    /**
     * 판정 불가(영문·이모지) 닉네임은 **받침 없음 쪽으로 떨어뜨린다.**
     *
     * 영문 이름의 조사는 한글 발음을 따라 갈리는데(`Kim` → "과", `Sua` → "와") **표기만으로는
     * 발음이 정해지지 않는다.** 서버가 추정하면 반드시 틀리는 경우가 생기므로 한쪽으로 고정한다.
     * 병기("와(과)")로 되돌아가는 것은 이 수정이 없애려던 바로 그 문투다.
     *
     * **숫자를 여기 함께 두지 않는 이유**: 숫자는 읽기가 하나로 정해져 있다.
     * **정해진 걸 모른 척하는 것과, 정해지지 않은 걸 찍는 것은 다르다.**
     */
    private fun wa(name: String): String = if (hasFinalConsonant(name) == true) "과" else "와"

    private fun neun(name: String): String = if (hasFinalConsonant(name) == true) "은" else "는"
}
