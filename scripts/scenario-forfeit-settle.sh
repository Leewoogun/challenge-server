#!/bin/bash
# 시나리오 — 1:1 POINT 판, 상대 기권 → 즉시 정산 (P10·P12) + 마감 뒤 기권 거부(challenge-detail-ux D2)
#
# 테스터2 ↔ 테스터3 POINT 5,000. ① 테스터3 기권 → 즉시 COMPLETED, 테스터2 가 판돈 10,000.
# ② 새 판을 만들어 마감을 당긴 뒤 기권 → 705 "마감이 지나 기권할 수 없어요".
# 판정 엔드포인트는 ②의 정리(만료가 아니라 판정)에만 쓴다 — 서버에 /dev/judge 가 없으면 ② 끝에서 멈춘다.
#
# 사용: PHONE_TESTER=1 scripts/scenario-forfeit-settle.sh
set -euo pipefail
cd "$(dirname "$0")"
: "${PHONE_TESTER:?PHONE_TESTER 를 지정해라 (1|2|3|none)}"
[ "$PHONE_TESTER" != 2 ] && [ "$PHONE_TESTER" != 3 ] || { echo "❌ 테스터2·3 을 스크립트가 맡는다 — PHONE_TESTER 는 1 또는 none"; exit 1; }
export PGPASSWORD="${PGPASSWORD:-postgres}"

./play.sh friend 2 3

echo "════ ① 기권 즉시 정산"
ID=$(./play.sh create 2 --to 3 --point 5000)
./play.sh accept 3 "$ID"
./play.sh forfeit 3 "$ID"
./play.sh status "$ID"
echo "  기대: COMPLETED · 테스터2 WIN 10000 / 테스터3 LOSE 0"

echo "════ ② 마감 뒤 기권은 거부"
ID2=$(./play.sh create 2 --to 3 --point 5000)
./play.sh accept 3 "$ID2"
# 마감만 당긴다(판정은 아직) — play.sh judge 와 같은 테스터 전용 가드를 쓴다.
psql -h localhost -U postgres -d challenge -qtA -c "UPDATE challenges SET challenge_date=(now() AT TIME ZONE 'Asia/Seoul')::date-1, deadline=((now() AT TIME ZONE 'Asia/Seoul')::date)::timestamp
  WHERE id=$ID2 AND NOT EXISTS (SELECT 1 FROM challenge_participants p JOIN users u ON u.id=p.user_id WHERE p.challenge_id=$ID2 AND u.kakao_id NOT BETWEEN 999000001 AND 999000003)" >/dev/null
./play.sh forfeit 3 "$ID2"
echo "  기대: 705 마감이 지나 기권할 수 없어요"
./play.sh judge "$ID2"
./play.sh status "$ID2"
echo "  기대: COMPLETED · 둘 다 미인증 → BOTH_LOSE · 소멸 없이 각자 5000 돌려받음(point-ledger L4)"
