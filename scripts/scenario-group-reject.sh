#!/bin/bash
# 시나리오 — 3인 그룹, 1명 거절 → 나머지끼리 진행 → 판정·정산 (G29 + point-bet)
#
# 테스터2 가 테스터1·3 에게 POINT 10,000 그룹 도전장을 보낸다. 테스터3 이 거절해도 판이 깨지지 않고(G29),
# 테스터1 이 수락하면 2명으로 시작한다. 테스터2 만 인증 → 지금 판정 → 테스터2 WIN 이 판돈 20,000 을 받는다.
# 테스터1 이 휴대폰 계정이면 수락·인증 단계는 휴대폰에서 하고 Enter 로 진행한다.
#
# 사용: PHONE_TESTER=1 scripts/scenario-group-reject.sh
# 🔴 판정 단계는 서버에 POST /api/v1/dev/judge 가 있어야 한다(이 코드로 재기동된 로컬 서버).
set -euo pipefail
cd "$(dirname "$0")"
: "${PHONE_TESTER:?PHONE_TESTER 를 지정해라 (1|2|3|none)}"
[ "$PHONE_TESTER" != 2 ] && [ "$PHONE_TESTER" != 3 ] || { echo "❌ 이 시나리오는 테스터2(신청)·3(거절)을 스크립트가 맡는다 — PHONE_TESTER 는 1 또는 none"; exit 1; }

step_phone() { echo "  📱 휴대폰(테스터1)에서 $1 하고 Enter"; read -r _; }

echo "════ 0. 준비"
./play.sh friend 2 1; ./play.sh friend 2 3

echo "════ 1. 테스터2 → 테스터1·3  POINT 10,000 그룹 신청"
ID=$(./play.sh create 2 --to 1 --to 3 --point 10000)
echo "  challengeId=$ID"

echo "════ 2. 테스터3 거절 (G29 — 판이 깨지지 않아야 한다: PENDING)"
./play.sh reject 3 "$ID"

echo "════ 3. 테스터1 수락 (마지막 응답 → 2명으로 시작: IN_PROGRESS)"
if [ "$PHONE_TESTER" = 1 ]; then step_phone "도전장을 수락(서명)"; else ./play.sh accept 1 "$ID"; fi
./play.sh status "$ID"

echo "════ 4. 테스터2 만 인증"
./play.sh verify 2 "$ID"

echo "════ 5. 지금 판정 (마감을 당겨 배치 실행)"
./play.sh judge "$ID"
./play.sh status "$ID"
echo "  기대: 테스터2 WIN 20000 / 테스터1 LOSE 0 / 테스터3 REJECTED -"
