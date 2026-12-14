#!/bin/bash
# 시나리오 — 포인트 부족 (point-bet P7)
#
# 신청자(SENDER) 가 POINT 10,000 으로 도전장을 보낸 **뒤** 받는 사람(TARGET) 의 잔액을 5,000 으로 낮춘다.
# (N7 이후 생성 시점에 초대자가 부족하면 생성 자체가 700 — 그래서 "받은 뒤 잔액이 줄어든" 경로로 만든다.)
#   - TARGET 이 스크립트 계정이면 → 수락을 시도해 705 "포인트가 부족해요" + 서명 미기록 + 잔액 불변을 확인한다.
#   - TARGET 이 휴대폰 계정이면 → 휴대폰 맹세 화면에서 "포인트가 부족해요" 안내 카드를 눈으로 확인한다.
# 끝나면 신청자가 도전장을 취소해 신청자 몫 10,000 이 환불되는지 확인하고, TARGET 잔액을 원래대로 되돌린다.
#
# 사용: PHONE_TESTER=1 scripts/scenario-point-short.sh [SENDER=2] [TARGET=1]
set -euo pipefail
cd "$(dirname "$0")"
SENDER="${1:-2}"; TARGET="${2:-1}"
: "${PHONE_TESTER:?PHONE_TESTER 를 지정해라 (1|2|3|none)}"
[ "$SENDER" != "$PHONE_TESTER" ] || { echo "❌ 신청자는 스크립트 계정이어야 한다(PHONE_TESTER=$PHONE_TESTER)"; exit 1; }

bal() { ./play.sh balance "$1" 2>&1 | sed -E 's/.*잔액: ([0-9]+).*/\1/'; }

echo "════ 0. 준비 — 친구 · 잔액"
./play.sh friend "$SENDER" "$TARGET"
ORIG_T=$(bal "$TARGET")
./play.sh balance "$SENDER" 100000
echo "════ 1. 테스터$SENDER → 테스터$TARGET  POINT 10,000 신청"
ID=$(./play.sh create "$SENDER" --to "$TARGET" --point 10000)
echo "  challengeId=$ID · 신청자 잔액 $(bal "$SENDER") (기대 90000)"
./play.sh balance "$TARGET" 5000   # 생성 뒤 잔액 감소

echo "════ 2. 테스터$TARGET 수락 시도 (잔액 5,000 < 판돈 10,000)"
if [ "$TARGET" = "$PHONE_TESTER" ]; then
  echo "  📱 휴대폰(테스터$TARGET) 홈 → 받은 도전장 → 맹세 화면에서 '포인트가 부족해요' 안내를 확인하고 Enter"
  read -r _
else
  ./play.sh accept "$TARGET" "$ID"
  echo "  수락자 잔액 $(bal "$TARGET") (기대 5000 — 불변)"
fi
./play.sh status "$ID"

echo "════ 3. 신청자 취소 → 신청자 환불"
./play.sh cancel "$SENDER" "$ID"
echo "  신청자 잔액 $(bal "$SENDER") (기대 100000)"

echo "════ 4. 정리 — 테스터$TARGET 잔액 원복 ($ORIG_T)"
./play.sh balance "$TARGET" "$ORIG_T"
