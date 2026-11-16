package com.lwg.challenge.core.challenge

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 선택된 마감 날짜를 `challenges` 테이블에 저장할 두 값으로 환산한 결과.
 *
 * @property challengeDate KST 기준 날짜. `challenges.challenge_date` (DATE) 에 그대로 저장.
 * @property deadline **KST 기준** 시각. `challenges.deadline` (TIMESTAMP, offset 미저장) 에 그대로 저장.
 */
data class ChallengeSchedule(
    val challengeDate: LocalDate,
    val deadline: LocalDateTime,
)

/**
 * 챌린지 마감 시각 환산기.
 *
 * ## ADR-0010 이후 대폭 단순해졌다
 *
 * 예전에는 `Instant`(UTC) 를 받아 KST 로 날짜를 뽑고 다시 UTC 로 되돌리는 왕복 환산을 했다.
 * 이제 **입출력이 전부 KST `LocalDateTime`** 이라 타임존 변환이 아예 없다.
 * 환산의 핵심은 하나뿐이다 — **"그 날짜 자정" 은 그날의 *끝*(= 익일 00:00)이지 시작이 아니다.** 범위 판정([isSelectable])은 그 옆의 작은 규칙이다.
 *
 * `challengeDate.atStartOfDay()` 를 그대로 쓰면 하루 전 자정(= 그날의 시작)이 되어 이미 지난
 * 시각이 나온다. 그래서 항상 `challengeDate + 1일` 의 00:00 을 마감으로 삼는다.
 *
 * 모든 함수가 `now` 를 명시적으로 받는다 — 숨은 `now()` 호출은 자정 경계 버그를 재현 불가능하게 만든다.
 *
 * ## 클라이언트는 날짜만 보낸다 (challenge-deadline-date)
 *
 * 앱은 마감 **날짜**(`yyyy-MM-dd`)를 고르고, 그 날짜의 끝(익일 00:00)은 여기서 만든다.
 * 클라이언트가 timestamp 를 보내지 않는다는 *"마감 기준 서버 일원화"* 규약(challenge-create 계약)은
 * 그대로다 — 기기 시계가 틀려도 앱이 보낼 수 있는 것은 [isSelectable] 이 허용하는 날짜뿐이다.
 * (예전에는 `TODAY`/`TOMORROW` enum 을 받았다 — challenge-deadline-date 에서 삭제.)
 */
object KstDeadlineCalculator {

    /** 선택 가능한 마감 날짜의 상한 — 오늘로부터 달력 기준 몇 개월 뒤까지인가 (spec D2). */
    const val MAX_MONTHS_AHEAD: Long = 3

    /**
     * [challengeDate] 를 `challengeDate` / `deadline` 으로 환산한다.
     *
     * 예) `challengeDate` = 2026-11-20 → deadline = 2026-11-21 00:00
     *
     * 범위 검증은 하지 않는다 — 호출부가 [isSelectable] 로 먼저 거른다.
     */
    fun scheduleFor(challengeDate: LocalDate): ChallengeSchedule =
        ChallengeSchedule(
            challengeDate = challengeDate,
            deadline = endOfDay(challengeDate),
        )

    /**
     * [challengeDate] 가 지금 고를 수 있는 마감 날짜인가 — `오늘 ≤ challengeDate ≤ 오늘.plusMonths(3)`, **양끝 포함**.
     *
     * 상한은 달력 기준이라 말일에서 clamp 된다: `now` = 11/30 → 상한 2/28 (평년).
     * 앱의 `LocalDate.plus(3, DateTimeUnit.MONTH)` 도 같은 규칙이라 양쪽 상한이 같다.
     *
     * 하한이 "오늘" 이므로 23:59 에 고른 오늘이 00:00 이후 도착하면 **거부된다**(조용히 다음 날로
     * 바꾸지 않는다 — 사용자가 고른 날짜와 다른 날짜로 챌린지가 걸리면 안 된다).
     *
     * @param now 기준 시각. **KST 벽시계**. 생성 요청 하나 안에서 환산·중복 검사·`createdAt` 과 같은 값이어야 한다.
     */
    fun isSelectable(challengeDate: LocalDate, now: LocalDateTime): Boolean {
        val today: LocalDate = now.toLocalDate()
        return challengeDate in today..today.plusMonths(MAX_MONTHS_AHEAD)
    }

    /**
     * [date] 가 끝나는 순간 = 익일 00:00.
     *
     * "자정" 을 하루의 끝으로 해석한다. 이 함수가 이 클래스의 존재 이유다.
     */
    fun endOfDay(date: LocalDate): LocalDateTime = date.plusDays(1).atStartOfDay()

    /**
     * 마감이 지났는지 판정한다.
     *
     * `EXPIRED` 상태로 전이시키는 배치가 아직 없어 조회/수락 시점에 lazy 하게 판정한다
     * (challenge-create spec 리스크 항목). DB 의 `status` 는 `PENDING` 인 채로 남는다.
     *
     * 마감 **정각은 아직 유효**하다 (`deadline == now` 이면 false) — 경계에서 사용자에게 유리한 쪽.
     *
     * 두 인자 모두 KST 여야 한다. 한쪽만 UTC 면 9시간 어긋나는데 타입으로는 구분되지 않으므로,
     * 호출부가 `Clock`/`KstTime` 을 통해서만 시각을 얻는 것이 유일한 방어선이다.
     */
    fun isExpired(deadline: LocalDateTime, now: LocalDateTime): Boolean = deadline < now
}
