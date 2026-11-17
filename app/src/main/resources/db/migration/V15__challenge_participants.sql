-- V15__challenge_participants.sql
-- group-challenge-schema (그룹 챌린지 ①, challenge-app #4): 챌린지의 두 사람을 **컬럼**에서 **참가자 행**으로 옮긴다.
--
-- ============================================================================
-- 🔴 운영 DB 에 실데이터가 있다. 이 파일을 적용하기 전에 반드시 백업한다 (deploy/README.md "DB 백업").
--    앱 기동이 곧 Flyway 실행이라 "새 이미지로 up" 이 이 파일의 실행이다 — 백업은 그 **전**이다.
-- ============================================================================
--
-- ── 왜 지금, 왜 기능 없이 구조만 ──────────────────────────────────────────────
--
-- 그룹(N명)을 얹으려면 challenger_/opponent_ 컬럼 쌍이 행으로 바뀌어야 한다. 그런데 판정·전적·랭킹·
-- 보관함·친구 전적·알림·기권이 전부 이 데이터에 기대고 있어서, 기능 추가와 섞으면 "이전 버그냐 새 기능
-- 버그냐" 를 가를 수 없다. 그래서 ①은 **겉동작을 바꾸지 않고 구조만** 옮긴다(예외: G12 중복 제한 제거).
--
-- ── 🔴 끝났을 때 출처가 하나다 ────────────────────────────────────────────────
--
-- 옮긴 컬럼은 **같은 파일에서 지운다.** 옛 컬럼과 참가자 행이 함께 살아 있으면 한쪽만 갱신하는 경로가
-- 생기는 순간 조용히 갈라지고, 그때 "어느 쪽이 진짜냐" 를 가릴 근거가 없다.
--
-- ── 한 트랜잭션이다 ────────────────────────────────────────────────────────────
--
-- Flyway 는 PostgreSQL 에서 마이그레이션 1개를 트랜잭션 1개로 실행하고, PG 의 DDL 은 트랜잭션에 묶인다.
-- 아래 3번 검증이 RAISE 하면 **CREATE·INSERT·DROP 전부가 롤백**되고 앱은 기동하지 않는다 —
-- 반쯤 옮겨진 상태는 존재할 수 없다. 조용한 손실 대신 배포 실패를 택한 것이다.

-- ========== 1. 참가자 테이블 ==========

CREATE TABLE challenge_participants (
    id             BIGSERIAL    PRIMARY KEY,
    challenge_id   BIGINT       NOT NULL REFERENCES challenges(id),
    user_id        BIGINT       NOT NULL REFERENCES users(id),
    role           VARCHAR(20)  NOT NULL,
    mission        TEXT,
    signature_data TEXT,
    signed_at      TIMESTAMP,
    outcome        VARCHAR(20),
    forfeited      BOOLEAN      NOT NULL DEFAULT FALSE,
    CONSTRAINT uq_challenge_participants_challenge_user UNIQUE (challenge_id, user_id)
);

-- 신청자는 챌린지당 정확히 1명이다 — 그룹(②)에서도 유효한 불변식이라 지금 건다.
CREATE UNIQUE INDEX uq_challenge_participants_one_challenger
    ON challenge_participants (challenge_id)
 WHERE role = 'CHALLENGER';

-- "내 챌린지" 를 찾는 모든 조회(홈·보관함·받은 도전장·친구 전적·알림)의 진입점이다.
-- challenge_id 축은 위 UNIQUE 가 받는다.
CREATE INDEX idx_challenge_participants_user ON challenge_participants (user_id);

-- 🔴 FK 에 ON DELETE 를 붙이지 않는다 — contracts 와 같은 판단(V7 "참고"). 챌린지 삭제는 서비스가
--    contract → 참가자 → 챌린지 순으로 **명시적으로** 지운다.

COMMENT ON TABLE challenge_participants IS
    '챌린지 참가자 1명 = 1행. 1:1 은 참가자 2명(CHALLENGER 1 + OPPONENT 1)인 경우다 — group-challenge-schema (결정 G2)';
COMMENT ON COLUMN challenge_participants.role IS
    'CHALLENGER(신청자, 챌린지당 정확히 1명) / OPPONENT(초대받은 사람)';
COMMENT ON COLUMN challenge_participants.mission IS
    '이 참가자의 미션. OPPONENT 는 수락 전까지 NULL — 수락하며 직접 입력한다 (V5 의 opponent_mission 의미 승계)';
COMMENT ON COLUMN challenge_participants.signature_data IS
    '서명 벡터 스트로크 JSON. 형식은 V7 의 contracts.challenger_signature_data 주석과 동일(v/g/s). NULL = 미서명 — soul-oath';
COMMENT ON COLUMN challenge_participants.signed_at IS
    'KST(UTC+9) 기준. 이 참가자가 맹세한 시각. NULL = 미서명. 🔑 수락 = 서명 원자(soul-oath)라 이 값이 곧 "수락했다" 이다 — 별도 응답 상태 컬럼을 두지 않는 이유 — ADR-0010';
COMMENT ON COLUMN challenge_participants.outcome IS
    '이 참가자 관점의 결과 = Outcome enum name. WIN / LOSE / DRAW / BOTH_LOSE(전원 패). NULL = 아직 판정 전. 규칙은 ChallengeVerdict.decideAll 이 유일한 출처다';
COMMENT ON COLUMN challenge_participants.forfeited IS
    '이 참가자가 기권했는가. 기권 시각 컬럼은 없다 — 1:1 기권은 즉시 COMPLETED 라 challenges.completed_at 이 기권 시각이다 (V12 근거 승계)';

-- ========== 2. 데이터 이전 — 챌린지 1건 → 참가자 2행 ==========
--
-- 서명은 contracts 에서, 결과는 challenges.result 를 **각자 관점**으로 풀어서, 기권은 forfeited_by 에서.
-- 결과 매핑은 ChallengeVerdict.outcomeFor 와 같다 (CHALLENGER_WIN 은 challenger 에게 WIN, opponent 에게 LOSE.
-- DRAW / BOTH_LOSE 는 관점 중립이라 양쪽 같은 값).
--
-- LEFT JOIN 인 이유: 계약서는 soul-oath 이후 생성분에만 있다. 없는 챌린지는 서명 NULL 로 옮겨지고,
-- 상세 응답의 contract=null 여부는 contracts 행의 존재로 그대로 결정된다.

INSERT INTO challenge_participants (challenge_id, user_id, role, mission, signature_data, signed_at, outcome, forfeited)
SELECT c.id,
       c.challenger_id,
       'CHALLENGER',
       c.challenger_mission,
       k.challenger_signature_data,
       k.challenger_signed_at,
       CASE c.result
           WHEN 'CHALLENGER_WIN' THEN 'WIN'
           WHEN 'OPPONENT_WIN'   THEN 'LOSE'
           WHEN 'DRAW'           THEN 'DRAW'
           WHEN 'BOTH_LOSE'      THEN 'BOTH_LOSE'
       END,
       COALESCE(c.forfeited_by = c.challenger_id, FALSE)
  FROM challenges c
  LEFT JOIN contracts k ON k.challenge_id = c.id;

INSERT INTO challenge_participants (challenge_id, user_id, role, mission, signature_data, signed_at, outcome, forfeited)
SELECT c.id,
       c.opponent_id,
       'OPPONENT',
       c.opponent_mission,
       k.opponent_signature_data,
       k.opponent_signed_at,
       CASE c.result
           WHEN 'CHALLENGER_WIN' THEN 'LOSE'
           WHEN 'OPPONENT_WIN'   THEN 'WIN'
           WHEN 'DRAW'           THEN 'DRAW'
           WHEN 'BOTH_LOSE'      THEN 'BOTH_LOSE'
       END,
       COALESCE(c.forfeited_by = c.opponent_id, FALSE)
  FROM challenges c
  LEFT JOIN contracts k ON k.challenge_id = c.id;

-- ========== 3. 이전 검증 — 어긋나면 전부 롤백 ==========
--
-- 옛 컬럼을 지우기 **전에** 옛 값과 새 값을 대조한다. 지운 뒤에는 대조할 원본이 없다.

DO $$
DECLARE
    challenge_count   BIGINT;
    participant_count BIGINT;
    unmapped_results  BIGINT;
    stray_forfeits    BIGINT;
    old_signatures    BIGINT;
    new_signatures    BIGINT;
BEGIN
    SELECT COUNT(*) INTO challenge_count FROM challenges;
    SELECT COUNT(*) INTO participant_count FROM challenge_participants;
    IF participant_count <> challenge_count * 2 THEN
        RAISE EXCEPTION 'V15: 참가자 행 수 % ≠ 챌린지 % × 2', participant_count, challenge_count;
    END IF;

    -- 모르는 result 값은 CASE 가 NULL 로 만든다 — 그게 결과 유실이다.
    SELECT COUNT(*) INTO unmapped_results
      FROM challenges c
      JOIN challenge_participants p ON p.challenge_id = c.id
     WHERE c.result IS NOT NULL AND p.outcome IS NULL;
    IF unmapped_results > 0 THEN
        RAISE EXCEPTION 'V15: 매핑되지 않은 challenges.result 가 있다 (참가자 % 행)', unmapped_results;
    END IF;

    -- 당사자가 아닌 기권자는 옮길 자리가 없다 — 그대로 두면 기권 사실이 사라진다.
    SELECT COUNT(*) INTO stray_forfeits
      FROM challenges c
     WHERE c.forfeited_by IS NOT NULL
       AND c.forfeited_by NOT IN (c.challenger_id, c.opponent_id);
    IF stray_forfeits > 0 THEN
        RAISE EXCEPTION 'V15: 당사자가 아닌 forfeited_by 가 % 건 있다', stray_forfeits;
    END IF;

    SELECT COUNT(challenger_signature_data) + COUNT(opponent_signature_data) INTO old_signatures FROM contracts;
    SELECT COUNT(signature_data) INTO new_signatures FROM challenge_participants;
    IF old_signatures <> new_signatures THEN
        RAISE EXCEPTION 'V15: 서명 수가 다르다 (contracts % → 참가자 %)', old_signatures, new_signatures;
    END IF;
END $$;

-- ========== 4. G12 — 중복 제한 제거 ==========
--
-- 같은 친구(들)·같은 마감일로 여러 판을 허용한다(사용자 결정 2026-11-17, 1:1 포함). V5 가 만든 이 인덱스가
-- 그 제한의 DB 쪽 최종 방어선이었다. 애플리케이션 쪽(rejectIfDuplicated)도 함께 지웠다.

DROP INDEX uq_challenges_active_pair_date;

-- ========== 5. 옛 2인 컬럼 제거 ==========
--
-- idx_challenges_challenger_status / idx_challenges_opponent_status 는 컬럼과 함께 사라진다.
-- idx_challenges_deadline_status 는 남는다 — 판정 배치(findDueByStatus)가 쓴다.

ALTER TABLE challenges
    DROP COLUMN challenger_id,
    DROP COLUMN opponent_id,
    DROP COLUMN challenger_mission,
    DROP COLUMN opponent_mission,
    DROP COLUMN result,
    DROP COLUMN forfeited_by;

ALTER TABLE contracts
    DROP COLUMN challenger_signature_data,
    DROP COLUMN challenger_signed_at,
    DROP COLUMN opponent_signature_data,
    DROP COLUMN opponent_signed_at;

COMMENT ON COLUMN contracts.is_finalized IS
    '전 참가자 서명 완료 여부. true 가 된 시점에만 challenges.status 가 IN_PROGRESS 로 전환된다. 서명 자체는 challenge_participants.signature_data 에 있다(V15). '
    '⚠️ ChallengeStatus.CONTRACT_SIGNING 은 도입하지 않았다 — 계약 완결 여부는 contract 의 속성이지 challenge 의 상태가 아니다 — soul-oath';

-- ========== 6. G14 — friend_records 삭제 ==========
--
-- 판정 서비스가 쓰기만 하고 읽는 곳이 0 이었다(2026-11-17 실측). 친구 전적은 원천(참가자 행)에서 집계한다.

DROP TABLE friend_records;
