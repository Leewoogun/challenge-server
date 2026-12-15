-- V19__point_ledger.sql
-- point-ledger (포인트 = 친구 간 돈 장부, challenge-cmp #7): 원장 상대방·새 사유·가입 지급 100,000·소멸 제거·
-- 친구 장부 뷰·정산 이력 테이블. spec L2·L4·L5·L15 "데이터 구조"·"마이그레이션", 계약 §1~§4·§9.
--
-- 🔴 운영 DB 에 실데이터가 있다 — 적용 전 백업 필수 (deploy/README.md §4-1).
--    point-bet 배포를 이 feature 까지 미뤘으므로(L16) V15·V16·V17·V18·V19 가 한 번의 기동에서 함께 적용된다.
--    Flyway 는 파일마다 트랜잭션이 따로라 V19 만 실패하면 V15~V18 은 적용된 채 남는다. V19 안에서는 맨 끝 검증(8번)이
--    실패하면 1~7 전부 롤백된다. 적용 뒤 되돌리기는 백업 복원 + 옛 이미지 태그뿐이다.
--
-- 🔴 이 파일은 **어떤 V18 상태에서도 실패하지 않아야 한다** — 두 모양을 Testcontainers 로 검증한다(PointLedgerMigrationTest):
--    (a) 운영: V17 직후와 같다 — 원장 = 사용자당 MIGRATION_GRANT 1,000,000 한 줄뿐(챌린지 원장 0행).
--    (b) 로컬 개발: 포인트 판을 해 본 DB — BET_LOCK·BET_REFUND·BET_PAYOUT 이 있고, play.sh balance 로 지급 행이
--        임의 금액일 수 있다. 단순히 900,000 을 빼면 잔액이 음수가 되는 사용자가 있다(이 시점엔 V17 CHECK 위반).
--
-- DB TimeZone = Asia/Seoul (V6) 이라 LOCALTIMESTAMP 가 곧 KST 벽시계다.

-- ========== 1. 원장 상대방 ==========
--
-- 친구 장부에 영향을 주는 행(BET_TRANSFER·SETTLE·FORFEIT)에만 채운다. FK users 를 건다 — 탈퇴는 users 행을 지우지 않고
-- 익명화하므로(V11) 상대방 행이 사라질 일이 없고, 존재하지 않는 사람과의 장부는 생기면 안 된다.

ALTER TABLE point_ledger ADD COLUMN counterparty_user_id BIGINT REFERENCES users(id);

-- ========== 2. 사유·부호·참조 CHECK 갱신 ==========
--
-- BET_PAYOUT 은 **레거시로 남긴다**(더 쓰지 않음, 계약 §9). point-bet 정산 지급이었는데 "누구에게서 받았는지"(상대방)가
-- 원장에 없어 BET_RELEASE + BET_TRANSFER 로 되살릴 수 없다. 운영에는 0행이다(V17 이 처음 배포되는 것이 이 배포 — L16),
-- 개발 DB 의 행은 잔액(points = Σ원장)을 이루는 사실이라 지우지 않는다.

ALTER TABLE point_ledger DROP CONSTRAINT ck_point_ledger_reason;
ALTER TABLE point_ledger DROP CONSTRAINT ck_point_ledger_amount_sign;
ALTER TABLE point_ledger DROP CONSTRAINT ck_point_ledger_challenge_ref;

ALTER TABLE point_ledger ADD CONSTRAINT ck_point_ledger_reason CHECK (reason IN (
    'SIGNUP_GRANT', 'MIGRATION_GRANT', 'BET_LOCK', 'BET_REFUND', 'BET_PAYOUT',
    'BET_RELEASE', 'BET_TRANSFER', 'SETTLE', 'FORFEIT'));

-- 부호: BET_LOCK 음수만 · 장부 사유(BET_TRANSFER·SETTLE·FORFEIT)는 ± 허용(0 금지) · 그 외(지급·환불·해제·레거시 지급) 양수.
ALTER TABLE point_ledger ADD CONSTRAINT ck_point_ledger_amount_sign CHECK (
       (reason = 'BET_LOCK' AND amount < 0)
    OR (reason IN ('BET_TRANSFER', 'SETTLE', 'FORFEIT') AND amount <> 0)
    OR (reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT', 'BET_REFUND', 'BET_PAYOUT', 'BET_RELEASE') AND amount > 0));

-- challenge_id: 지급·정산 확정·포기만 챌린지와 무관하다.
ALTER TABLE point_ledger ADD CONSTRAINT ck_point_ledger_challenge_ref CHECK (
    (reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT', 'SETTLE', 'FORFEIT')) = (challenge_id IS NULL));

-- 상대방: 장부 사유에만, 자기 자신은 안 된다.
ALTER TABLE point_ledger ADD CONSTRAINT ck_point_ledger_counterparty CHECK (
    (reason IN ('BET_TRANSFER', 'SETTLE', 'FORFEIT')) = (counterparty_user_id IS NOT NULL)
    AND (counterparty_user_id IS NULL OR counterparty_user_id <> user_id));

-- ========== 3. 유니크(멱등 안전망) 정리 ==========
--
-- 기존 UNIQUE(challenge_id, user_id, reason) 는 BET_TRANSFER 에서 깨진다 — 한 판에서 한 사람이 여러 상대와 행을 가진다.
-- 4열 UNIQUE(challenge_id, user_id, reason, counterparty_user_id) 하나로 바꾸면 Postgres 가 NULL 을 서로 다르게 봐
-- BET_LOCK·REFUND·RELEASE(상대방 NULL)의 이중 기록을 못 막는다. NULLS NOT DISTINCT 로 바꾸면 이번엔 SETTLE
-- (challenge_id NULL)이 쌍당 1회로 묶여 버린다(정산은 여러 번 한다). 그래서 사유 집합별 **부분 유니크**로 나눈다:
--   ① 챌린지 사유·상대방 없음 (challenge_id, user_id, reason)                 — LOCK·REFUND·RELEASE·레거시 PAYOUT 각 1회
--   ② BET_TRANSFER        (challenge_id, user_id, counterparty_user_id)      — 한 판 한 쌍, 사람마다 1행(계약 §2 "한 판 = 한 줄")
--   ③ 지급                (user_id)                                         — SIGNUP_GRANT/MIGRATION_GRANT 중 하나만(V17 규칙 유지)
--   ④ FORFEIT             (user_id, counterparty_user_id)                    — 탈퇴는 한 번, 상대마다 한 번(L12)
--   SETTLE 은 유니크가 없다 — 같은 쌍이 여러 번 정산한다. 이중 확정은 point_settlements(아래 6번)와 상태 가드가 막는다.
--
-- ⚠️ V17 의 uq_point_ledger_grant 는 `WHERE challenge_id IS NULL` 이었다 — SETTLE·FORFEIT 도 challenge_id 가 NULL 이라
--    그대로 두면 지급 행과 충돌한다. 사유로 조건을 바꾼다.

ALTER TABLE point_ledger DROP CONSTRAINT uq_point_ledger_challenge_user_reason;
DROP INDEX uq_point_ledger_grant;

CREATE UNIQUE INDEX uq_point_ledger_challenge_user_reason ON point_ledger (challenge_id, user_id, reason)
    WHERE challenge_id IS NOT NULL AND counterparty_user_id IS NULL;

CREATE UNIQUE INDEX uq_point_ledger_transfer ON point_ledger (challenge_id, user_id, counterparty_user_id)
    WHERE reason = 'BET_TRANSFER';

CREATE UNIQUE INDEX uq_point_ledger_grant ON point_ledger (user_id)
    WHERE reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT');

CREATE UNIQUE INDEX uq_point_ledger_forfeit ON point_ledger (user_id, counterparty_user_id)
    WHERE reason = 'FORFEIT';

-- 조회 인덱스: 챌린지별 원장(정산·상세 myTransfers)은 위 부분 인덱스가 조건 때문에 받지 못한다 → 따로.
-- 친구별 장부(계약 §2 — 내 행 중 이 친구가 상대방, id DESC 커서)와 뷰 집계용.
CREATE INDEX idx_point_ledger_challenge ON point_ledger (challenge_id) WHERE challenge_id IS NOT NULL;
CREATE INDEX idx_point_ledger_counterparty ON point_ledger (user_id, counterparty_user_id, id)
    WHERE counterparty_user_id IS NOT NULL;

COMMENT ON COLUMN point_ledger.counterparty_user_id IS
    '친구 장부의 상대방. BET_TRANSFER·SETTLE·FORFEIT 에만 non-null(ck_point_ledger_counterparty). '
    '쌍마다 내 행 합 = −(상대 행 합) — point-ledger';

COMMENT ON TABLE point_ledger IS
    '포인트 원장(append-only, 장부의 원본 — L15). BET_LOCK 음수, BET_TRANSFER/SETTLE/FORFEIT ±, 그 외 양수. '
    '지급·SETTLE·FORFEIT 만 challenge_id NULL. BET_PAYOUT 은 레거시(V19 이전 개발 데이터, 더 쓰지 않음). '
    'challenge_id 는 FK 없음(챌린지 물리 삭제 후에도 남는다). 불변식: users.points = Σamount — point-bet·point-ledger';

-- ========== 4. 가입 지급 100,000 (L2) ==========
--
-- 값 100000 = PointPolicy.SIGNUP_GRANT_AMOUNT (domain/model). 둘 중 하나를 바꾸면 다른 쪽도 맞춘다.
--
-- 규칙 — 지급 행(SIGNUP_GRANT/MIGRATION_GRANT, 사용자당 최대 1행)이 있는 사용자마다, 현재 잔액 S·지급액 G 에 대해
--     새 지급액 G' = GREATEST(100000, G − S),   새 잔액 = S − G + G'
--   · S − G + 100000 ≥ 0 이면 G' = 100000 — 운영 모양(a)은 S = G = 1,000,000 이라 전원 정확히 100,000.
--   · 아니면 G' = G − S (> 100000) 로 새 잔액이 정확히 0 — 개발 모양(b)에서 지급액보다 많이 잃은 상태(묶인 판돈 포함)라도
--     음수가 되지 않는다. 이 사람은 장부상 "100,000 보다 조금 더 받은" 것이 되는데, 운영엔 생기지 않는 개발 데이터 보정이다.
--   · 지급 행과 잔액을 **같은 차이(G' − G)** 만큼 움직이므로 사용자별 `points = Σ원장` 이 그대로 유지된다(8번에서 검증).
--   · 지급 행이 없는 사용자(V17 당시 탈퇴자 — 잔액 0, 원장 없음)는 건드리지 않는다.
-- 지급 행 금액을 고치는 것은 원장 append-only 의 예외다 — 운영 원장이 아직 배포 전이라(L16) "1,000,000 을 줬다가 900,000 을
-- 회수했다" 는 기록을 남길 이유가 없다. 새 사유를 만들지 않는다.

CREATE TEMPORARY TABLE v19_grant_fix ON COMMIT DROP AS
SELECT l.id      AS ledger_id,
       l.user_id AS user_id,
       l.amount  AS old_amount,
       GREATEST(100000, l.amount - u.points) AS new_amount
  FROM point_ledger l
  JOIN users u ON u.id = l.user_id
 WHERE l.reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT');

UPDATE users u
   SET points = u.points + (f.new_amount - f.old_amount)
  FROM v19_grant_fix f
 WHERE u.id = f.user_id;

UPDATE point_ledger l
   SET amount = f.new_amount
  FROM v19_grant_fix f
 WHERE l.id = f.ledger_id;

-- ========== 5. 소멸 제거 — challenges.burned_point 삭제 ==========
--
-- L4 로 소멸이 없어졌다(받는 사람이 없으면 기권하지 않은 사람 전원이 받는다). 고정 0 으로 남기면 "항상 0 인 컬럼" 을
-- 읽고 쓰는 코드가 남아 규칙이 있는 것처럼 보인다 — 지운다. 개발 DB 의 기존 값(과거 소멸 기록)은 버린다:
-- 그 판의 원장(BET_LOCK 만 있고 지급 없음)이 이미 같은 사실을 말한다. API 로 나간 적 없는 컬럼이다(wire 영향 없음).

ALTER TABLE challenges DROP CONSTRAINT ck_challenges_burned_point;
ALTER TABLE challenges DROP COLUMN burned_point;

COMMENT ON COLUMN challenge_participants.payout IS
    '판 종료로 잔액에 돌아온 포인트 = 이 사람의 BET_RELEASE + BET_TRANSFER 합(point-ledger 계약 §6). '
    '받지 않는 사람 0. 정산된 POINT 판의 SIGNED 전원 non-null(0 포함). TEXT·정산 전·미서명 NULL';

-- ========== 5-1. 잔액 음수 허용 — SETTLE(받는 쪽)만 (L19) ==========
--
-- L19: "받았어요" 확정(SETTLE 받는 쪽 −m)은 받는 사람 잔액이 음수가 되어도 허용한다(실제 돈은 이미 오갔다). 그래서 V17 의
-- `ck_users_points_non_negative` 를 지운다. 🔴 대신 "잔액이 0 이상에서 음수로 내려가는 경로는 SETTLE 받는 쪽 하나뿐" 을
-- **코드(포트 분리)와 테스트로** 지킨다 — DB 는 사유별 경로를 구분할 수 없다(UPDATE users 문장에는 원장 사유가 없다):
--   · PointRepository.change            — 조건부: 차감은 `points + d >= 0` 일 때만(BET_LOCK·FORFEIT 등), 증가는 항상.
--   · PointRepository.debitTransferPayer — 판 종료 낸 사람: `points < 0 OR points - x >= 0`(새로 음수가 되지 않는다).
--   · PointRepository.debitSettleReceiver — 무조건, SETTLE 받는 쪽 전용.
-- 검증: PointLifecycleE2ETest I1(원장 id 순 누적합 — 0 이상→음수 행은 SETTLE 뿐, BET_LOCK 직후 ≥ 0).
-- 이 파일의 지급 보정(4번)은 음수를 만들지 않는다 — 8번 검증이 그대로 `points < 0` 0행을 본다.

ALTER TABLE users DROP CONSTRAINT ck_users_points_non_negative;

COMMENT ON COLUMN users.points IS
    '포인트 잔액(= 걸 수 있는 한도, L3) = 이 사용자 point_ledger.amount 합계. 변경은 조건부 UPDATE 한 문장 + 원장 1행으로만 '
    '(PointLedgerJpaRepository). 음수 가능 — 0 이상→음수는 SETTLE 받는 쪽만(L19), 음수인 동안 포인트 판 불가. '
    'UserEntity 에 매핑하지 않는다(로그인 MERGE lost update 방지) — point-bet·point-ledger';

-- ========== 6. 친구 장부 뷰 (L15) ==========
--
-- 원장이 유일한 원본이고 이 뷰는 그 합산이다 — 친구 쌍 잔액 테이블을 따로 두지 않는다(갱신 누락·동시성·수기 수정 방지).
-- 양수 = 받을 돈, 음수 = 줄 돈. 0 인 쌍도 행이 있다(정산으로 0 이 된 쌍) — 목록에서 0 을 빼는 것은 조회 쪽 몫(계약 §1).

CREATE VIEW friend_point_balances AS
SELECT user_id, counterparty_user_id AS friend_id, SUM(amount) AS balance
  FROM point_ledger
 WHERE counterparty_user_id IS NOT NULL
 GROUP BY user_id, counterparty_user_id;

COMMENT ON VIEW friend_point_balances IS
    '친구별 장부(point-ledger L15) = point_ledger 상대방 행 합. 양수 받을 돈, 음수 줄 돈. (u,f) = −(f,u)';

-- ========== 7. 정산 이력 (계약 §3·§4) ==========
--
-- 알림·이력용이다 — **장부의 원본이 아니다**(원본은 원장 SETTLE 두 줄). 한 행 = 한 번의 정산 시도:
--   · "보냈어요"(§3) → sent_at·amount 를 쓴 미확정 행. 같은 쌍에 미확정이 있으면 금액이 바뀐 경우 그 행을 덮어쓴다.
--   · "받았어요"(§4) → 미확정 행에 confirmed_at(+ 확정 금액). "보냈어요" 없이 확정하면 sent_at NULL 인 확정 행을 만든다.
-- payer = 줄 돈이 있던 쪽(보낸 사람), receiver = 받을 돈이 있던 쪽.
--
-- 쌍당 미확정 1건 — 방향과 무관하게(LEAST/GREATEST) 묶는다. 장부 방향이 뒤집혀 낡은 "보냈어요" 가 남았을 때 반대 방향
-- 미확정이 하나 더 생기지 않게 해, §1 `sentAmount` 가 쌍마다 하나로 정해진다(덮어쓰기는 T-B3 서비스 몫).

CREATE TABLE point_settlements (
    id           BIGSERIAL PRIMARY KEY,
    payer_id     BIGINT    NOT NULL REFERENCES users(id),
    receiver_id  BIGINT    NOT NULL REFERENCES users(id),
    amount       BIGINT    NOT NULL,
    sent_at      TIMESTAMP,
    confirmed_at TIMESTAMP,
    created_at   TIMESTAMP NOT NULL DEFAULT LOCALTIMESTAMP,
    updated_at   TIMESTAMP NOT NULL DEFAULT LOCALTIMESTAMP,
    CONSTRAINT ck_point_settlements_amount CHECK (amount > 0),
    CONSTRAINT ck_point_settlements_parties CHECK (payer_id <> receiver_id),
    -- 미확정 행은 "보냈어요" 로만 생긴다.
    CONSTRAINT ck_point_settlements_state CHECK (sent_at IS NOT NULL OR confirmed_at IS NOT NULL)
);

CREATE UNIQUE INDEX uq_point_settlements_open_pair
    ON point_settlements (LEAST(payer_id, receiver_id), GREATEST(payer_id, receiver_id))
    WHERE confirmed_at IS NULL;

CREATE INDEX idx_point_settlements_payer ON point_settlements (payer_id);
CREATE INDEX idx_point_settlements_receiver ON point_settlements (receiver_id);

COMMENT ON TABLE point_settlements IS
    '정산 "보냈어요"/"받았어요" 이력(point-ledger 계약 §3·§4). 장부 원본 아님 — 확정 시 원장 SETTLE 두 줄이 원본. '
    '쌍당 미확정(confirmed_at NULL) 최대 1건(uq_point_settlements_open_pair, 방향 무관)';
COMMENT ON COLUMN point_settlements.amount IS '보냈어요 시점 금액(미확정) / 확정 금액(확정). 1 이상';
COMMENT ON COLUMN point_settlements.sent_at IS '"보냈어요" 시각(KST). 보냈어요 없이 확정했으면 NULL';
COMMENT ON COLUMN point_settlements.confirmed_at IS '"받았어요" 확정 시각(KST). NULL = 미확정';

-- ========== 7-1. 알림 어휘 (계약 §8) ==========
--
-- V8/V12/V16 이 notifications.type 주석에 어휘를 못박고 "타입 추가 시 갱신" 을 요구했다(NotificationTypeTest 가 목록 대조).
-- SETTLEMENT_SENT(18자)·SETTLEMENT_CONFIRMED(20자) — VARCHAR(30) 안이다. 정산 2종의 reference_id 는 챌린지가 아니라 상대 userId.

COMMENT ON COLUMN notifications.type IS
    'NotificationType enum name. CHALLENGE_REQUEST / CHALLENGE_ACCEPTED / CHALLENGE_REJECTED / CHALLENGE_FORFEITED / CHALLENGE_STARTED / REMIND / OPPONENT_VERIFIED / RESULT / TAUNT / FRIEND_REQUEST / SETTLEMENT_SENT / SETTLEMENT_CONFIRMED. SIGN_REQUEST 는 폐기됨(soul-oath 에서 수락=서명 원자화로 대상 상태 소멸) — push-fcm §0.6 / challenge-forfeit T-B4 / group-challenge / point-ledger';

COMMENT ON COLUMN notifications.reference_id IS
    '알림 타입에 따라 참조 대상이 다르다. CHALLENGE_REQUEST/CHALLENGE_ACCEPTED/CHALLENGE_REJECTED/OPPONENT_VERIFIED/CHALLENGE_FORFEITED/CHALLENGE_STARTED 6종은 challenges.id, SETTLEMENT_SENT/SETTLEMENT_CONFIRMED 2종은 상대(보낸·받은 사람) users.id. FK 제약을 걸지 않는 이유가 이것이다 — 타입 추가 시 이 주석을 갱신할 것 — push-fcm §0.6 / challenge-forfeit T-B4 / group-challenge / point-ledger';

-- ========== 8. 검증 — 어긋나면 전부 롤백 ==========

DO $$
DECLARE
    bad_sum        BIGINT;
    bad_negative   BIGINT;
    bad_grant      BIGINT;
    bad_ops_shape  BIGINT;
    counterparty   BIGINT;
    view_rows      BIGINT;
    fixed_cnt      BIGINT;
    grant_cnt      BIGINT;
BEGIN
    -- 불변식 4: 사용자마다 points = Σ원장.
    SELECT COUNT(*) INTO bad_sum FROM users u
     WHERE u.points <> (SELECT COALESCE(SUM(l.amount), 0) FROM point_ledger l WHERE l.user_id = u.id);
    -- 잔액 ≥ 0 — 보정 결과를 본다(L19 로 CHECK 는 지웠지만 이 배포 시점엔 SETTLE 이 없어 음수가 있을 수 없다).
    SELECT COUNT(*) INTO bad_negative FROM users WHERE points < 0;
    -- 지급 행은 전부 100,000 이상, 100,000 을 넘는 것은 잔액이 0 으로 보정된 사람뿐.
    SELECT COUNT(*) INTO bad_grant FROM point_ledger l JOIN users u ON u.id = l.user_id
     WHERE l.reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT')
       AND (l.amount < 100000 OR (l.amount > 100000 AND u.points <> 0));
    -- 운영 모양(챌린지 원장이 없는 사용자)은 잔액이 정확히 100,000 이다.
    SELECT COUNT(*) INTO bad_ops_shape FROM users u
     WHERE EXISTS (SELECT 1 FROM point_ledger l WHERE l.user_id = u.id AND l.reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT'))
       AND NOT EXISTS (SELECT 1 FROM point_ledger l WHERE l.user_id = u.id AND l.challenge_id IS NOT NULL)
       AND u.points <> 100000;
    -- 아직 장부 행이 없다(새 사유는 이 배포부터 쓴다) — 뷰도 비어 있다.
    SELECT COUNT(*) INTO counterparty FROM point_ledger WHERE counterparty_user_id IS NOT NULL;
    SELECT COUNT(*) INTO view_rows FROM friend_point_balances;
    SELECT COUNT(*) INTO fixed_cnt FROM v19_grant_fix;
    SELECT COUNT(*) INTO grant_cnt FROM point_ledger WHERE reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT');

    IF bad_sum <> 0 OR bad_negative <> 0 OR bad_grant <> 0 OR bad_ops_shape <> 0
       OR counterparty <> 0 OR view_rows <> 0 OR fixed_cnt <> grant_cnt THEN
        RAISE EXCEPTION 'V19 검증 실패: 잔액<>원장합 % / 잔액<0 % / 지급 보정 어긋남 % / 운영 모양 잔액<>100000 % / 상대방 행 % / 뷰 행 % / 보정 % <> 지급 %',
            bad_sum, bad_negative, bad_grant, bad_ops_shape, counterparty, view_rows, fixed_cnt, grant_cnt;
    END IF;
END $$;
