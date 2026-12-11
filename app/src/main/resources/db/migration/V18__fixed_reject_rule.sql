-- V18__fixed_reject_rule.sql
-- group-challenge G29: 거절 규칙 고정 — 누가 거절하든 항상 "남은 사람끼리"(서명 2명 이상이면 계속, 아니면 파기).
-- 규칙을 고르는 기능이 없어졌으므로 challenges.reject_rule 컬럼과 CHECK 제약을 지운다.
--
-- 왜 V16 을 고치지 않고 새 파일인가: V16(reject_rule 추가)은 아직 운영에 배포되지 않았지만 이미 main 에 머지된
-- 파일이다. 머지된 마이그레이션은 수정하지 않는다(CLAUDE.md) — 로컬·테스트 DB 에 적용된 체크섬이 어긋난다.
--
-- 🔴 배포: V15·V16·V17·V18 은 한 번의 기동에서 함께 적용된다. 적용 전 DB 백업 필수 (deploy/README.md §4-1).
--    Flyway 는 파일마다 트랜잭션이 따로라 V18 만 실패하면 V15~V17 은 적용된 채 남는다 — 되돌리기는 백업 복원 + 옛 이미지 태그뿐이다.
--
-- 기존 행의 값(V16 DEFAULT 'CANCEL_ALL' 백필 포함)은 버린다 — 서버가 더 이상 읽지 않는다.

ALTER TABLE challenges DROP CONSTRAINT ck_challenges_reject_rule;

ALTER TABLE challenges DROP COLUMN reject_rule;
