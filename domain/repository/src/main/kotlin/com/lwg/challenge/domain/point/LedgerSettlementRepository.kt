package com.lwg.challenge.domain.point

/**
 * 정산 이력(`point_settlements`, point-ledger 계약 §3·§4) 영속성 추상. 구현체는 `:infra:repositoryimpl` 의
 * `LedgerSettlementRepositoryImpl`.
 *
 * 🔴 장부의 원본이 아니다 — 금액의 원본은 원장(`PointRepository`)이다. 여기는 "보냈어요" 기록·확정 이력뿐이다.
 */
interface LedgerSettlementRepository {

    /**
     * 두 사람 사이의 **미확정** 행 — 방향 무관(쌍당 최대 1건, `uq_point_settlements_open_pair`). 없으면 null.
     * 잠그지 않는다 — 호출부가 두 사용자 행을 먼저 잠근다(`PointRepository.lockUsers`).
     */
    fun findOpenBetween(userA: Long, userB: Long): LedgerSettlement?

    /** [userId] 가 보낸 사람이거나 받는 사람인 **미확정** 행 전부(상대마다 최대 1건). 장부 목록(§1) 한 번에 읽기용. */
    fun findOpenInvolving(userId: Long): List<LedgerSettlement>

    /** 저장. `id == null` 이면 INSERT, 있으면 UPDATE. 즉시 flush 한다(부분 유니크 위반이 이 지점에서 터지게). */
    fun save(settlement: LedgerSettlement): LedgerSettlement

    /** 행 삭제 — 장부 방향이 뒤집혀 의미를 잃은 미확정 행 정리용(`LedgerService.confirm`). */
    fun deleteById(id: Long)
}
