# scripts/

| 파일 | 용도 |
|---|---|
| `play.sh` | **E2E 상대역 스크립트** (e2e-harness 1단계) — 휴대폰 한 대로 다인 상태를 만들 때 나머지 테스터 역할 |
| `scenario-*.sh` | `play.sh` 묶음 시나리오 |
| `deploy.sh` | 운영 배포 (`deploy/README.md`) |
| `soul-oath.sh` · `e2e-off.sh` | 과거 feature 실서버 검증 하네스 |

# play.sh — E2E 상대역

휴대폰에서는 테스터 한 명으로 앱을 쓰고, **다른 테스터 역할은 터미널에서 이 스크립트가 API 로 대신한다.**
테스터 계정은 dev-test-login 의 `테스터1~3`(`kakao_id 999000001~3`)이다.

## 준비

1. **로컬 서버**를 테스트 로그인을 켠 채로 띄운다 — `CHALLENGE_DEV_TEST_LOGIN_ENABLED=true`(루트 `.env` 에 이미 있다).
   `play.sh judge` 를 쓰려면 `POST /api/v1/dev/judge` 가 들어간 코드로 띄워야 한다(같은 플래그일 때만 존재).
2. **휴대폰** — debug 빌드, 서버 주소를 이 Mac 의 로컬 서버로(`local.properties` 의 `challenge_api_base_url_android`),
   로그인 화면의 테스트 로그인 버튼으로 테스터 한 명(예: 테스터1) 로그인.
3. **터미널** — 휴대폰에 로그인한 번호를 알려 준다. 🔴 필수다(없으면 스크립트가 거부한다).
   ```bash
   export PHONE_TESTER=1        # 휴대폰을 안 쓰면 none
   ```
   그 번호는 스크립트가 **절대 로그인하지 않는다** — test-login 은 refresh 토큰을 회전시켜 앱 세션을 끊는다.
   그 사람 몫의 동작(수락·인증 등)은 휴대폰에서 한다.

## 명령

```
play.sh login N                                   테스터N 토큰 확보(캐시: ~/.cache/challenge-play)
play.sh friend A B                                A·B 친구 맺기(이미 친구면 통과, 휴대폰 쪽은 수락만 안내)
play.sh create N --to M [--to K] (--point X | --text "치킨") [--date YYYY-MM-DD] [--mission ".."]
                                                  테스터N 이 도전장 신청(서명 포함). stdout = challengeId
play.sh accept N ID [미션]                         수락(서명)
play.sh reject N ID / start N ID / forfeit N ID / cancel N ID
play.sh verify N ID [사진.jpg]                     인증 제출(없으면 기본 사진 생성)
play.sh judge [ID]                                지금 판정 — ID 가 있으면 그 챌린지 마감을 오늘 00:00 으로 당긴 뒤 배치 실행
play.sh balance N [값]                            잔액 조회/설정(로컬 DB, 원장 불변식 유지)
play.sh status ID                                 참가자별 응답·인증·결과·받은 포인트·잔액 (DB 읽기)
play.sh ledger N [M]                              테스터N 의 장부 목록(GET /ledger), M 을 주면 테스터M 과의 친구별 장부
play.sh settle-sent N M                           테스터N(줄 돈 있는 쪽)이 테스터M 에게 "보냈어요" — M 에게 SETTLEMENT_SENT 알림
play.sh settle-confirm N M [금액]                  테스터N(받을 돈 있는 쪽)이 테스터M 에게서 "받았어요" — 금액을 빼면 서버 confirmAmount 그대로,
                                                  일부러 다른 금액을 주면 705 `금액이 바뀌었어요…` 확인
```
테스터 번호는 전부 1~3 으로 쓴다(`--to 1` = 테스터1). 휴대폰 계정의 userId 는 DB 에서 읽는다.

## 시나리오

| 스크립트 | 내용 | 휴대폰 |
|---|---|---|
| `scenario-point-short.sh [SENDER=2] [TARGET=1]` | POINT 10,000 신청 → 받는 사람 잔액 5,000 → 수락 705 / 맹세 화면 부족 안내 → 취소 환불 | TARGET 이 휴대폰이면 맹세 화면 확인 |
| `scenario-group-reject.sh` | 3인 그룹 → 테스터3 거절(판 유지, G29) → 테스터1 수락으로 시작 → 테스터2 만 인증 → 판정 → 테스터2 가 20,000 | 테스터1 이 휴대폰이면 수락을 휴대폰에서 |
| (수동) 정산 | `judge` 로 판을 끝낸 뒤 `ledger 2` → `settle-sent 2 1`(휴대폰 테스터1 에게 알림) → 휴대폰에서 받았어요, 또는 `settle-confirm 3 2` | 받을 쪽이 휴대폰이면 받았어요를 휴대폰에서 |
| `scenario-forfeit-settle.sh` | 1:1 기권 즉시 정산 / 마감 뒤 기권 705 → 판정 BOTH_LOSE 각자 돌려받음(L4) | 안 씀(테스터2·3) |

## 🔒 안전장치

| 장치 | 동작 |
|---|---|
| 로컬 전용 | `BASE`(기본 `http://localhost:8080`)·`PGHOST` 가 localhost / 127.0.0.1 이 아니면 즉시 종료 |
| 휴대폰 세션 보호 | `PHONE_TESTER` 미지정이면 거부, 그 번호로 login 거부 |
| 실데이터 보호 | DB 쓰기는 테스터(999000001~3) 행만. `judge ID` 는 참가자 전원이 테스터인 챌린지만 마감을 당긴다 |
| 운영 경로 없음 | `/api/v1/dev/judge` 는 `challenge.dev.test-login.enabled=true` 일 때만 존재(`TestLoginEnabledCondition`) + JWT 필요. 운영은 404 |
| 토큰 캐시 | `~/.cache/challenge-play/` (권한 700/600). 살아 있으면 재사용해 refresh 회전을 줄인다 |
