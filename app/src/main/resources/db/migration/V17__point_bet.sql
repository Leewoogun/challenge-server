-- V17__point_bet.sql
-- point-bet (포인트 배팅, challenge-cmp #5): 잔액·원장·포인트 내기·지급액. 계약 api-contract.md §9.
--
-- 🔴 운영 DB 에 실데이터가 있다 — 적용 전 백업 (deploy/README.md §4-1). 아래 5번이 기존 users 전원의 잔액을 쓰고
--    원장을 만든다. Flyway 는 이 파일을 한 트랜잭션으로 돌리므로 6번 검증이 실패하면 1~5 전부 롤백된다.
--    적용 뒤 되돌리기는 백업 복원 + 옛 이미지 태그뿐이다.
--
-- DB TimeZone = Asia/Seoul (V6) 이라 LOCALTIMESTAMP 가 곧 KST 벽시계다.

-- ========== 1. 잔액 ==========
--
-- 🔴 JPA 엔티티(UserEntity)에 매핑하지 않는다 — 로그인의 사용자 MERGE(전 컬럼 UPDATE)가 다른 트랜잭션의
-- 차감·지급을 옛 값으로 덮는 lost update 를 막기 위해서다. 쓰는 경로는 PointLedgerJpaRepository 의
-- 조건부 UPDATE 한 문장뿐이다. (ddl-auto: validate 는 매핑 안 된 컬럼을 허용한다.)

ALTER TABLE users ADD COLUMN points BIGINT NOT NULL DEFAULT 0;

ALTER TABLE users ADD CONSTRAINT ck_users_points_non_negative CHECK (points >= 0);

COMMENT ON COLUMN users.points IS
    '포인트 잔액 = 이 사용자 point_ledger.amount 합계. 변경은 UPDATE ... WHERE points + :d >= 0 한 문장 + 원장 1행으로만. '
    'UserEntity 에 매핑하지 않는다(로그인 MERGE lost update 방지) — point-bet';

-- ========== 2. 원장 ==========
--
-- 🔴 challenge_id 에 FK 를 걸지 않는다 — 신청 취소·탈퇴가 challenges 행을 물리 삭제해도
-- 그 챌린지의 BET_LOCK / BET_REFUND 원장은 남아야 한다.

CREATE TABLE point_ledger (
    id           BIGSERIAL   PRIMARY KEY,
    user_id      BIGINT      NOT NULL REFERENCES users(id),
    challenge_id BIGINT,
    reason       VARCHAR(20) NOT NULL,
    amount       BIGINT      NOT NULL,
    created_at   TIMESTAMP   NOT NULL DEFAULT LOCALTIMESTAMP,
    -- 이중 차감·이중 환불·이중 지급의 DB 안전망.
    CONSTRAINT uq_point_ledger_challenge_user_reason UNIQUE (challenge_id, user_id, reason),
    CONSTRAINT ck_point_ledger_reason CHECK (reason IN
        ('SIGNUP_GRANT', 'MIGRATION_GRANT', 'BET_LOCK', 'BET_REFUND', 'BET_PAYOUT')),
    CONSTRAINT ck_point_ledger_amount_sign CHECK (
        (reason = 'BET_LOCK' AND amount < 0) OR (reason <> 'BET_LOCK' AND amount > 0)),
    CONSTRAINT ck_point_ledger_challenge_ref CHECK (
        (reason IN ('SIGNUP_GRANT', 'MIGRATION_GRANT')) = (challenge_id IS NULL))
);

-- 지급(challenge_id NULL)은 위 UNIQUE 가 NULL 을 서로 다르게 봐 막지 못한다 → 부분 유니크로.
-- 🔴 (user_id) 단위다 — 사유별이 아니다. 한 사람은 SIGNUP_GRANT(신규 가입) 또는 MIGRATION_GRANT(이 배포 시점 가입자)
--    중 **하나만** 받는다. 사유별로 두면 둘이 함께 쌓이는 것을 막지 못한다.
CREATE UNIQUE INDEX uq_point_ledger_grant ON point_ledger (user_id) WHERE challenge_id IS NULL;

CREATE INDEX idx_point_ledger_user ON point_ledger (user_id);
-- challenge_id 조회는 uq_point_ledger_challenge_user_reason 의 선두 컬럼이 받는다.

COMMENT ON TABLE point_ledger IS
    '포인트 원장(append-only). BET_LOCK 음수, 그 외 양수. 지급 사유만 challenge_id NULL. '
    'challenge_id 는 FK 없음(챌린지 물리 삭제 후에도 남는다). 불변식: users.points = Σamount — point-bet';

-- ========== 3. 챌린지 내기 ==========
--
-- 기존 행은 전부 TEXT 다(진행 중·대기 중 포함) — DEFAULT 가 곧 기존 행의 올바른 값이다.

ALTER TABLE challenges ADD COLUMN bet_type     VARCHAR(10) NOT NULL DEFAULT 'TEXT';
ALTER TABLE challenges ADD COLUMN bet_point    BIGINT;
ALTER TABLE challenges ADD COLUMN burned_point BIGINT;
ALTER TABLE challenges ALTER COLUMN bet_content DROP NOT NULL;

ALTER TABLE challenges ADD CONSTRAINT ck_challenges_bet CHECK (
       (bet_type = 'TEXT'  AND bet_content IS NOT NULL AND bet_point IS NULL)
    OR (bet_type = 'POINT' AND bet_content IS NULL     AND bet_point IS NOT NULL AND bet_point >= 1));

ALTER TABLE challenges ADD CONSTRAINT ck_challenges_burned_point CHECK (
    burned_point IS NULL OR (bet_type = 'POINT' AND burned_point >= 0));

COMMENT ON COLUMN challenges.bet_type IS
    'TEXT | POINT. 기존 행은 전부 TEXT(진행 중·대기 중 포함) — point-bet';
COMMENT ON COLUMN challenges.bet_content IS
    'TEXT 내기 문구. POINT 면 NULL(ck_challenges_bet) — point-bet';
COMMENT ON COLUMN challenges.bet_point IS
    'POINT 내기 1인당 금액(≥1). TEXT 면 NULL — point-bet';
COMMENT ON COLUMN challenges.burned_point IS
    '정산 시 소멸한 포인트. 받는 사람(WIN/DRAW) 없으면 판돈 전체, 있으면 0. 정산 전·TEXT 는 NULL. '
    'Σpayout + burned = 판돈 — point-bet';

-- ========== 4. 참가자 지급액 ==========

ALTER TABLE challenge_participants ADD COLUMN payout BIGINT;

ALTER TABLE challenge_participants ADD CONSTRAINT ck_challenge_participants_payout CHECK (
    payout IS NULL OR payout >= 0);

COMMENT ON COLUMN challenge_participants.payout IS
    '정산으로 받은 포인트. 정산된 POINT 판의 SIGNED 전원 non-null(0 포함). TEXT·정산 전·미서명 NULL — point-bet';

-- ========== 5. 기존 가입자 지급 (P1) ==========
--
-- 값 1000000 = PointPolicy.SIGNUP_GRANT_AMOUNT (domain/model). 둘 중 하나를 바꾸면 다른 쪽도 맞춘다.
-- 대상: status <> 'DELETED' 사용자만(ACTIVE·SUSPENDED). 탈퇴자(DELETED)는 points 0 그대로, 원장 없음 —
-- 아무도 쓸 수 없는 잔액을 만들지 않는다(오케스트레이터 결정).

UPDATE users SET points = 1000000 WHERE status <> 'DELETED';

INSERT INTO point_ledger (user_id, challenge_id, reason, amount, created_at)
SELECT id, NULL, 'MIGRATION_GRANT', 1000000, LOCALTIMESTAMP
  FROM users
 WHERE status <> 'DELETED';

-- ========== 6. 검증 — 어긋나면 전부 롤백 ==========

DO $$
DECLARE
    live_cnt    BIGINT;
    grant_cnt   BIGINT;
    bad_live    BIGINT;
    bad_deleted BIGINT;
    bad_sum     BIGINT;
    blank_bet   BIGINT;
BEGIN
    SELECT COUNT(*) INTO live_cnt  FROM users WHERE status <> 'DELETED';
    SELECT COUNT(*) INTO grant_cnt FROM point_ledger WHERE reason = 'MIGRATION_GRANT';
    SELECT COUNT(*) INTO bad_live    FROM users WHERE status <> 'DELETED' AND points <> 1000000;
    SELECT COUNT(*) INTO bad_deleted FROM users WHERE status = 'DELETED' AND points <> 0;
    SELECT COUNT(*) INTO bad_sum FROM users u
     WHERE u.points <> (SELECT COALESCE(SUM(l.amount), 0) FROM point_ledger l WHERE l.user_id = u.id);
    -- 도메인 Bet.Text 는 빈 문구(Kotlin isBlank)를 거부한다 — 이런 행이 있으면 읽는 순간 서버가 던진다. 배포 전에 드러낸다.
    -- btrim 은 ASCII 스페이스만 자른다 — 탭·개행·NBSP·전각 공백(U+3000) 등 유니코드 공백까지 정규식으로 본다.
    SELECT COUNT(*) INTO blank_bet FROM challenges
     WHERE bet_type = 'TEXT'
       AND bet_content ~ '^[[:space:]\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]*$';

    IF grant_cnt <> live_cnt OR bad_live <> 0 OR bad_deleted <> 0 OR bad_sum <> 0 OR blank_bet <> 0 THEN
        RAISE EXCEPTION 'V17 검증 실패: 비탈퇴 사용자 % / MIGRATION_GRANT % / 비탈퇴 잔액<>1000000 % / 탈퇴 잔액<>0 % / 잔액<>원장합 % / 빈 TEXT 내기 %',
            live_cnt, grant_cnt, bad_live, bad_deleted, bad_sum, blank_bet;
    END IF;
END $$;
