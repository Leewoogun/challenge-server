-- V16__group_challenge.sql
-- group-challenge (그룹 챌린지 ②, challenge-app #4): N명 기능에 필요한 컬럼 2개.
--
-- 🔴 운영 DB 에 실데이터가 있다 — 적용 전 백업 (deploy/README.md §4-1). 아래 4번이 기존 행을 고친다.
--
-- ①(V15)이 참가자 행 구조를 만들었고, 그 표("②가 이 스키마에 자연스럽게 얹히는가")가 예고한 두 자리다.
-- 기권 시각 컬럼은 만들지 않는다 — 그 시각을 쓰는 화면이 없다(Challenge KDoc).

-- ========== 1. 거절 시 규칙 (결정 G3) ==========
--
-- 챌린지 단위 속성이라 challenges 에 둔다. 기존 행은 전부 1:1 이고, 1:1 은 두 규칙의 결과가 같아
-- 서버가 항상 CANCEL_ALL 로 저장한다 — DEFAULT 가 곧 기존 행의 올바른 값이다.

ALTER TABLE challenges
    ADD COLUMN reject_rule VARCHAR(20) NOT NULL DEFAULT 'CANCEL_ALL';

ALTER TABLE challenges
    ADD CONSTRAINT ck_challenges_reject_rule CHECK (reject_rule IN ('CANCEL_ALL', 'CONTINUE'));

COMMENT ON COLUMN challenges.reject_rule IS
    '누가 거절하면: CANCEL_ALL(한 명이라도 거절하면 파기, 기본) / CONTINUE(남은 사람끼리, 서명 2명 이상). '
    '참가자 2명이면 결과가 같아 항상 CANCEL_ALL. 계약서 본문에 문장으로 들어간다(3명 이상) — group-challenge 결정 G3';

-- ========== 2. 거절 표지 (결정 G3·G9) ==========
--
-- 수락은 이미 signed_at 이 표현한다(수락 = 서명 원자, V15 주석). 거절만 더한다. 시각이 아니라 불리언인 이유:
-- 거절 시각을 쓰는 화면이 없고, 기존 REJECTED 행은 시각을 알 수 없어 백필할 값이 없다.

ALTER TABLE challenge_participants
    ADD COLUMN rejected BOOLEAN NOT NULL DEFAULT FALSE;

-- 서명한 사람은 거절할 수 없다(서명한 맹세는 무를 수 없다).
ALTER TABLE challenge_participants
    ADD CONSTRAINT ck_challenge_participants_signed_or_rejected CHECK (NOT (rejected AND signed_at IS NOT NULL));

COMMENT ON COLUMN challenge_participants.rejected IS
    '거절했거나 "지금 시작"(G9)으로 빠졌다(미응답자는 거절 처리). 응답 = signed_at 있음 → SIGNED / rejected → REJECTED / 그 외 WAITING. '
    'signed_at 과 동시에 참일 수 없다 — group-challenge';

-- ========== 3. 기존 REJECTED 1:1 의 상대 행 백필 ==========
--
-- V15 까지 1:1 거절은 challenges.status = 'REJECTED' 로만 남았다. 그 상대 행은 서명이 없어 백필하지 않으면
-- 응답이 WAITING 으로 읽힌다 — 상세의 참가 현황이 *"응답 대기"* 를 그린다. 거절한 사람은 서명하지 않은 OPPONENT 다.

UPDATE challenge_participants p
   SET rejected = TRUE
  FROM challenges c
 WHERE c.id = p.challenge_id
   AND c.status = 'REJECTED'
   AND p.role = 'OPPONENT'
   AND p.signed_at IS NULL;

-- ========== 4. 백필 검증 — 어긋나면 전부 롤백 ==========

DO $$
DECLARE
    rejected_challenges BIGINT;
    rejected_rows       BIGINT;
BEGIN
    SELECT COUNT(*) INTO rejected_challenges FROM challenges WHERE status = 'REJECTED';
    SELECT COUNT(*) INTO rejected_rows FROM challenge_participants WHERE rejected;
    -- 1:1 만 존재하므로 REJECTED 챌린지 1건 = 거절 행 1개다.
    IF rejected_rows <> rejected_challenges THEN
        RAISE EXCEPTION 'V16: 거절 행 % ≠ REJECTED 챌린지 %', rejected_rows, rejected_challenges;
    END IF;
END $$;

-- ========== 5. 알림 어휘 — CHALLENGE_STARTED 추가 (DML 0) ==========
--
-- V8/V12 가 notifications.type 주석에 어휘를 못박고 "타입 추가 시 갱신" 을 요구했다.
-- CHALLENGE_STARTED — 신청자의 "지금 시작"(G9). 수신자 = 서명한 다른 참가자 + 응답하지 않아 빠진 사람.
-- reference_id = challenges.id. 이름 17자로 VARCHAR(30) 안이다.

COMMENT ON COLUMN notifications.type IS
    'NotificationType enum name. CHALLENGE_REQUEST / CHALLENGE_ACCEPTED / CHALLENGE_REJECTED / CHALLENGE_FORFEITED / CHALLENGE_STARTED / REMIND / OPPONENT_VERIFIED / RESULT / TAUNT / FRIEND_REQUEST. SIGN_REQUEST 는 폐기됨(soul-oath 에서 수락=서명 원자화로 대상 상태 소멸) — push-fcm §0.6 / challenge-forfeit T-B4 / group-challenge';

COMMENT ON COLUMN notifications.reference_id IS
    '알림 타입에 따라 참조 대상이 다르다. 현재 발송되는 CHALLENGE_REQUEST/CHALLENGE_ACCEPTED/CHALLENGE_REJECTED/OPPONENT_VERIFIED/CHALLENGE_FORFEITED/CHALLENGE_STARTED 6종은 전부 challenges.id. FK 제약을 걸지 않는 이유가 이것이다 — 타입 추가 시 이 주석을 갱신할 것 — push-fcm §0.6 / challenge-forfeit T-B4 / group-challenge';
