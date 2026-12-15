#!/bin/bash
# play.sh — E2E 상대역 스크립트 (e2e-harness 1단계)
#
# 휴대폰 한 대로는 그룹·거절·잔액 부족 같은 "여러 사람이 주고받아야 생기는 상태" 를 만들 수 없다.
# 사용자는 휴대폰에서 테스터 한 명으로 앱을 쓰고, **나머지 테스터 역할은 이 스크립트가 API 로 대신한다.**
# 사용법 전체는 scripts/README.md.
#
# ════════ 🔒 안전 제약 (soul-oath.sh · e2e-off.sh 승계) ════════
#   1. 로컬 서버 전용 — BASE 의 호스트가 localhost / 127.0.0.1 이 아니면 즉시 종료한다. DB 도 localhost 만.
#   2. 휴대폰 계정 보호 — test-login 은 refresh 토큰을 회전시켜 **그 계정의 앱 세션을 끊는다.**
#      PHONE_TESTER(1|2|3|none) 를 반드시 지정해야 하고, 그 번호로는 login 하지 않는다(그 사람 몫은 휴대폰에서).
#   3. 실데이터 보호 — DB 쓰기는 **테스터(kakao_id 999000001~3) 행만**. 그 외 users·friendships 는 읽지도 쓰지 않는다.
#      판정용 마감 당기기는 참가자 전원이 테스터인 챌린지만 한다.
#   4. 판정 즉시 실행은 서버의 `POST /api/v1/dev/judge` — 테스트 로그인과 같은 fail-closed 조건 뒤에만 존재한다.
set -euo pipefail

BASE="${BASE:-http://localhost:8080}"
API="$BASE/api/v1"
PGHOST_="${PGHOST:-localhost}"
export PGPASSWORD="${PGPASSWORD:-postgres}"
PSQL=(psql -h "$PGHOST_" -U "${PGUSER:-postgres}" -d "${PGDATABASE:-challenge}" -v ON_ERROR_STOP=1 -qtA)
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/challenge-play"
KAKAO_BASE=999000000
SIG='{"v":1,"g":1000,"s":[[123,456,130,460],[700,200,705,210]]}'

die() { printf '❌ %s\n' "$*" >&2; exit 1; }
info() { printf '%s\n' "$*" >&2; }

# ─── 안전 검사 ───────────────────────────────────────────────

host_of() { python3 -c 'import sys,urllib.parse;print(urllib.parse.urlparse(sys.argv[1]).hostname or "")' "$1"; }
case "$(host_of "$BASE")" in
  localhost|127.0.0.1) ;;
  *) die "로컬 서버 전용이다 — BASE=$BASE 는 거부한다 (localhost / 127.0.0.1 만)" ;;
esac
case "$PGHOST_" in localhost|127.0.0.1) ;; *) die "로컬 DB 전용이다 — PGHOST=$PGHOST_ 는 거부한다" ;; esac

require_phone() {
  case "${PHONE_TESTER:-}" in
    1|2|3|none) ;;
    *) die "PHONE_TESTER 를 지정해라 — 휴대폰에 로그인한 테스터 번호(1|2|3), 휴대폰을 안 쓰면 none.
   예) export PHONE_TESTER=1   (그 계정은 스크립트가 로그인하지 않는다 — 앱 세션이 끊긴다)" ;;
  esac
}
is_phone() { [ "${PHONE_TESTER:-}" = "$1" ]; }
check_no() { case "$1" in 1|2|3) ;; *) die "테스터 번호는 1~3 이다: '$1'" ;; esac; }

# ─── 공통 ────────────────────────────────────────────────────

sql() { "${PSQL[@]}" -c "$1"; }
# JSON 경로 추출. 경로는 argv 로 넘긴다(문자열 중첩 따옴표 금지 — soul-oath.sh 교훈).
jget() { python3 -c 'import sys,json
d=json.load(sys.stdin)
try:
  v=eval("d"+sys.argv[1]); print("" if v is None else v)
except Exception: print("")' "$1"; }
uid_of() { check_no "$1"; local id; id=$(sql "SELECT id FROM users WHERE kakao_id=$((KAKAO_BASE+$1))"); [ -n "$id" ] || die "테스터$1 계정이 DB 에 없다 — 한 번 login 하거나 휴대폰에서 테스터 로그인해라"; echo "$id"; }
show() { python3 -c 'import sys,json
d=json.load(sys.stdin)
if d.get("error"): print("  → %s %s" % (d.get("code"), d.get("message")))
else: print("  → 200 " + json.dumps(d.get("data"), ensure_ascii=False))' >&2; }
# 응답이 에러면 메시지를 찍고 실패 종료
ok_or_die() { local r="$1"; [ "$(printf '%s' "$r" | jget "['error']")" = "False" ] || die "$(printf '%s' "$r" | jget "['code']") $(printf '%s' "$r" | jget "['message']")"; }

# 토큰 — 캐시가 살아 있으면 재사용한다(재로그인 = refresh 회전을 줄인다)
token() {
  local n="$1"; check_no "$n"; require_phone
  is_phone "$n" && die "테스터$n 은 휴대폰 계정이다(PHONE_TESTER=$PHONE_TESTER) — 스크립트가 로그인하면 앱 세션이 끊긴다. 이 동작은 휴대폰에서 해라"
  mkdir -p "$CACHE"; chmod 700 "$CACHE"
  local f="$CACHE/tester$n.token" t=""
  if [ -f "$f" ]; then
    t=$(cat "$f")
    [ "$(curl -s -m 5 -o /dev/null -w '%{http_code}' "$API/users/me" -H "Authorization: Bearer $t")" = "200" ] || t=""
  fi
  if [ -z "$t" ]; then
    local r; r=$(curl -s -m 10 -X POST "$API/auth/test-login" -H 'Content-Type: application/json' -d "{\"testUserNo\":$n}") \
      || die "서버($BASE)에 연결할 수 없다"
    t=$(printf '%s' "$r" | jget "['data']['accessToken']")
    [ -n "$t" ] || die "테스터$n 로그인 실패 — challenge.dev.test-login.enabled=true 로 서버가 떠 있는지 확인: $r"
    (umask 077; printf '%s' "$t" > "$f")
  fi
  echo "$t"
}
call() { # call <tester> <METHOD> <path> [json]
  local t; t=$(token "$1")
  if [ $# -ge 4 ]; then curl -s -m 20 -X "$2" "$API$3" -H "Authorization: Bearer $t" -H 'Content-Type: application/json' -d "$4"
  else curl -s -m 20 -X "$2" "$API$3" -H "Authorization: Bearer $t"; fi
}
any_script_tester() { for n in 1 2 3; do is_phone "$n" || { echo "$n"; return; }; done; die "스크립트가 쓸 테스터가 없다"; }
json_str() { python3 -c 'import sys,json;print(json.dumps(sys.argv[1]))' "$1"; }

# ─── 명령 ────────────────────────────────────────────────────

cmd_login() { local t; t=$(token "$1"); info "✅ 테스터$1 로그인 (userId=$(uid_of "$1"), 토큰 캐시 $CACHE/tester$1.token)"; : "$t"; }

cmd_friend() { # friend A B — 이미 친구면 통과
  local a="$1" b="$2" ua ub st; ua=$(uid_of "$a"); ub=$(uid_of "$b")
  st=$(sql "SELECT status FROM friendships WHERE (requester_id=$ua AND receiver_id=$ub) OR (requester_id=$ub AND receiver_id=$ua) ORDER BY id DESC LIMIT 1")
  [ "$st" = "ACCEPTED" ] && { info "✅ 테스터$a ↔ 테스터$b 이미 친구"; return; }
  # 요청은 스크립트 쪽 사람이 보낸다(휴대폰 쪽이면 수락만 휴대폰에서).
  local req="$a" rcv="$b" ur="$ua" uv="$ub"
  is_phone "$a" && { req="$b"; rcv="$a"; ur="$ub"; uv="$ua"; }
  is_phone "$req" && die "둘 다 휴대폰 계정일 수 없다"
  if [ "$st" != "PENDING" ]; then
    info "· 테스터$req → 테스터$rcv 친구 요청"; call "$req" POST /friends/requests "{\"receiverId\":$uv}" | show
  fi
  local rid; rid=$(sql "SELECT id FROM friendships WHERE requester_id=$ur AND receiver_id=$uv AND status='PENDING'")
  [ -n "$rid" ] || rid=$(sql "SELECT id FROM friendships WHERE requester_id=$uv AND receiver_id=$ur AND status='PENDING'")
  [ -n "$rid" ] || die "대기 중인 친구 요청을 찾지 못했다"
  local accepter; accepter=$(sql "SELECT CASE WHEN receiver_id=$ua THEN '$a' ELSE '$b' END FROM friendships WHERE id=$rid")
  if is_phone "$accepter"; then info "📱 휴대폰(테스터$accepter)에서 친구 요청을 수락해라"; return; fi
  info "· 테스터$accepter 수락"; call "$accepter" POST "/friends/requests/$rid/accept" | show
}

cmd_create() { # create N --to M [--to K] (--point X | --text "..") [--date YYYY-MM-DD] [--mission ..]
  local n="$1"; shift; local tos=() bt="" bc="null" bp="null" date="" mission="운동 30분"
  while [ $# -gt 0 ]; do case "$1" in
    --to) tos+=("$(uid_of "$2")"); shift 2 ;;
    --point) bt=POINT; bp="$2"; shift 2 ;;
    --text) bt=TEXT; bc=$(json_str "$2"); shift 2 ;;
    --date) date="$2"; shift 2 ;;
    --mission) mission="$2"; shift 2 ;;
    *) die "create: 알 수 없는 인자 '$1'" ;; esac; done
  [ ${#tos[@]} -ge 1 ] || die "create: --to 가 필요하다"
  [ -n "$bt" ] || die "create: --point <금액> 또는 --text <내용> 중 하나"
  [ -n "$date" ] || date=$(TZ=Asia/Seoul date +%F)
  local ids; ids=$(IFS=,; echo "${tos[*]}")
  local body; body="{\"opponentIds\":[$ids],\"myMission\":$(json_str "$mission"),\"betType\":\"$bt\",\"betContent\":$bc,\"betPoint\":$bp,\"challengeDate\":\"$date\",\"signature\":$(json_str "$SIG")}"
  local r; r=$(call "$n" POST /challenges "$body"); printf '%s' "$r" | show
  ok_or_die "$r"; printf '%s' "$r" | jget "['data']['challengeId']"
}

cmd_accept()  { call "$1" POST "/challenges/$2/accept" "{\"myMission\":$(json_str "${3:-책 10쪽}"),\"signature\":$(json_str "$SIG")}" | show; }
cmd_reject()  { call "$1" POST "/challenges/$2/reject" | show; }
cmd_start()   { call "$1" POST "/challenges/$2/start" | show; }
cmd_forfeit() { call "$1" POST "/challenges/$2/forfeit" | show; }
cmd_cancel()  { call "$1" DELETE "/challenges/$2" | show; }

sample_photo() {
  local jpg="$CACHE/sample.jpg"
  if [ ! -f "$jpg" ]; then
    mkdir -p "$CACHE"
    python3 - "$CACHE/sample.bmp" <<'PY'
import struct,sys
w=h=64; row=(w*3+3)//4*4
px=b''.join(bytes([(x*4)%256,(y*4)%256,160]) for y in range(h) for x in range(w))
data=b''.join(px[y*w*3:(y+1)*w*3]+b'\0'*(row-w*3) for y in range(h))
open(sys.argv[1],'wb').write(b'BM'+struct.pack('<IHHI',54+len(data),0,0,54)+struct.pack('<IiiHHIIiiII',40,w,h,1,24,0,len(data),2835,2835,0,0)+data)
PY
    sips -s format jpeg "$CACHE/sample.bmp" --out "$jpg" >/dev/null || die "기본 사진 생성 실패(sips)"
  fi
  echo "$jpg"
}
cmd_verify() { # verify N ID [사진]
  local photo="${3:-$(sample_photo)}"; [ -f "$photo" ] || die "사진 파일이 없다: $photo"
  local t; t=$(token "$1")
  curl -s -m 30 -X POST "$API/challenges/$2/verification" -H "Authorization: Bearer $t" -F "photo=@$photo;type=image/jpeg" | show
}

cmd_judge() { # judge [ID] — ID 가 있으면 그 챌린지의 마감을 지금 이전으로 당긴 뒤 배치 실행
  if [ $# -ge 1 ]; then
    local id="$1" bad st
    st=$(sql "SELECT status FROM challenges WHERE id=$id"); [ -n "$st" ] || die "챌린지 $id 가 없다"
    bad=$(sql "SELECT count(*) FROM challenge_participants p JOIN users u ON u.id=p.user_id WHERE p.challenge_id=$id AND u.kakao_id NOT BETWEEN $((KAKAO_BASE+1)) AND $((KAKAO_BASE+3))")
    [ "$bad" = "0" ] || die "챌린지 $id 에 테스터가 아닌 참가자가 있다 — 마감을 당기지 않는다(실데이터 보호)"
    case "$st" in IN_PROGRESS|PENDING) ;; *) die "챌린지 $id 는 $st — 판정·만료 대상이 아니다" ;; esac
    # 마감 = challenge_date 익일 00:00(KST). 어제 날짜로 옮기면 마감 = 오늘 00:00 ≤ 지금 → 배치 대상.
    sql "UPDATE challenges SET challenge_date = (now() AT TIME ZONE 'Asia/Seoul')::date - 1, deadline = ((now() AT TIME ZONE 'Asia/Seoul')::date)::timestamp WHERE id=$id" >/dev/null
    info "· 챌린지 $id 마감을 오늘 00:00 으로 당김 ($st)"
  fi
  local r; r=$(call "$(any_script_tester)" POST /dev/judge)
  [ "$(printf '%s' "$r" | jget "['code']")" = "200" ] || die "판정 실행 실패 — 서버에 /api/v1/dev/judge 가 없으면 새 코드로 재기동해야 한다: $r"
  printf '%s' "$r" | show
}

cmd_balance() { # balance N [값]
  local n="$1" u; u=$(uid_of "$n")
  if [ $# -ge 2 ]; then
    local v="$2" bet; [[ "$v" =~ ^[0-9]+$ ]] || die "잔액은 0 이상 정수"
    # 원장 불변식(points = Σ원장)을 지킨다 — 지급 행 금액을 목표 - Σ(지급 외 원장) 로 맞춘다.
    # V19 이후 SETTLE·FORFEIT 도 challenge_id 가 NULL 이라 지급 행은 사유로 고른다.
    bet=$(sql "SELECT COALESCE(SUM(amount),0) FROM point_ledger WHERE user_id=$u AND reason NOT IN ('SIGNUP_GRANT','MIGRATION_GRANT')")
    [ $((v - bet)) -gt 0 ] || die "목표 $v 는 묶인·정산 포인트($bet)를 반영하면 지급액이 0 이하가 된다"
    sql "BEGIN;
      UPDATE point_ledger SET amount=$((v - bet)) WHERE user_id=$u AND reason IN ('SIGNUP_GRANT','MIGRATION_GRANT');
      UPDATE users SET points=$v WHERE id=$u AND kakao_id BETWEEN $((KAKAO_BASE+1)) AND $((KAKAO_BASE+3));
      COMMIT;" >/dev/null
  fi
  info "테스터$n 잔액: $(sql "SELECT points FROM users WHERE id=$u") (원장 합 $(sql "SELECT COALESCE(SUM(amount),0) FROM point_ledger WHERE user_id=$u"))"
}

cmd_status() { # status ID — DB 읽기 전용 요약
  local id="$1"
  sql "SELECT '챌린지 '||id||' · '||status||' · '||bet_type||' '||COALESCE(bet_point::text, bet_content)||' · 마감 '||deadline FROM challenges WHERE id=$id"
  "${PSQL[@]}" -F $'\t' -c "SELECT u.nickname,
      CASE WHEN p.signed_at IS NOT NULL THEN 'SIGNED' WHEN p.rejected THEN 'REJECTED' ELSE 'WAITING' END AS response,
      COALESCE(v.status,'-') AS verify, CASE WHEN p.forfeited THEN 'forfeit' ELSE '' END AS f,
      COALESCE(p.outcome,'-') AS outcome, COALESCE(p.payout::text,'-') AS payout, u.points
    FROM challenge_participants p JOIN users u ON u.id=p.user_id
    LEFT JOIN verifications v ON v.challenge_id=p.challenge_id AND v.user_id=p.user_id
    WHERE p.challenge_id=$id ORDER BY p.id" | awk -F'\t' 'BEGIN{printf "  %-8s %-9s %-9s %-8s %-10s %-8s %s\n","이름","응답","인증","기권","결과","받음","잔액"}{printf "  %-8s %-9s %-9s %-8s %-10s %-8s %s\n",$1,$2,$3,$4,$5,$6,$7}'
}

# ─── 장부·정산 (point-ledger 계약 §1~§4) ─────────────────────

cmd_ledger() { # ledger N [M] — 테스터N 의 장부 목록, M 이 있으면 테스터M 과의 친구별 장부(첫 페이지)
  if [ $# -ge 2 ]; then call "$1" GET "/friends/$(uid_of "$2")/ledger" | show
  else call "$1" GET "/ledger" | show; fi
}

cmd_settle_sent() { # settle-sent N M — 테스터N(줄 돈 있는 쪽)이 테스터M 에게 "보냈어요"
  call "$1" POST "/friends/$(uid_of "$2")/settlement/sent" | show
}

cmd_settle_confirm() { # settle-confirm N M [금액] — 테스터N(받을 돈 있는 쪽)이 테스터M 에게서 "받았어요"
  local friend; friend=$(uid_of "$2")
  local amount="${3:-}"
  if [ -z "$amount" ]; then
    # 앱과 같이 서버의 confirmAmount 를 그대로 expectedAmount 로 쓴다(L9 를 스크립트가 계산하지 않는다).
    local r; r=$(call "$1" GET "/friends/$friend/ledger?size=1"); ok_or_die "$r"
    amount=$(printf '%s' "$r" | jget "['data']['confirmAmount']")
    [ -n "$amount" ] || die "테스터$1 은 테스터$2 에게서 받을 돈이 없다(confirmAmount null)"
    info "· confirmAmount=$amount 로 확정"
  else
    [[ "$amount" =~ ^[0-9]+$ ]] || die "금액은 0 이상 정수(불일치 705 확인용으로 일부러 다른 값을 넣어도 된다)"
  fi
  call "$1" POST "/friends/$friend/settlement/confirm" "{\"expectedAmount\":$amount}" | show
}

usage() { sed -n '/^## 명령/,/^## /p' "$(dirname "$0")/README.md" 2>/dev/null | sed '$d' || true; exit "${1:-0}"; }

[ $# -ge 1 ] || usage 1
c="$1"; shift
case "$c" in
  login) [ $# -eq 1 ] || usage 1; cmd_login "$1" ;;
  friend) [ $# -eq 2 ] || usage 1; require_phone; cmd_friend "$1" "$2" ;;
  create) [ $# -ge 1 ] || usage 1; cmd_create "$@" ;;
  accept) [ $# -ge 2 ] || usage 1; cmd_accept "$@" ;;
  reject|start|forfeit|cancel) [ $# -eq 2 ] || usage 1; "cmd_$c" "$1" "$2" ;;
  verify) [ $# -ge 2 ] || usage 1; cmd_verify "$@" ;;
  judge) require_phone; cmd_judge "$@" ;;
  balance) [ $# -ge 1 ] || usage 1; cmd_balance "$@" ;;
  status) [ $# -eq 1 ] || usage 1; cmd_status "$1" ;;
  ledger) [ $# -ge 1 ] && [ $# -le 2 ] || usage 1; cmd_ledger "$@" ;;
  settle-sent) [ $# -eq 2 ] || usage 1; cmd_settle_sent "$1" "$2" ;;
  settle-confirm) [ $# -ge 2 ] && [ $# -le 3 ] || usage 1; cmd_settle_confirm "$@" ;;
  -h|--help|help) usage 0 ;;
  *) die "알 수 없는 명령 '$c' — scripts/play.sh help" ;;
esac
