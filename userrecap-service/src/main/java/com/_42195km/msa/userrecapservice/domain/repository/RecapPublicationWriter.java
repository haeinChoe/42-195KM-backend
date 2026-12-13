package com._42195km.msa.userrecapservice.domain.repository;

/**
 * 리캡을 교체하는 트랜잭션 안에서 월별 발행(publication)과 발송 대기열(outbox)을 함께 만드는 포트.
 * 리캡과 outbox가 따로 저장되면 "리캡은 새 값인데 발송 대상은 옛 값" 같은 어긋남이 생기므로, 모든 메서드는
 * 호출한 쪽의 트랜잭션 안에서만 실행된다(트랜잭션이 없으면 예외).
 */
public interface RecapPublicationWriter {

	/**
	 * 해당 월의 발행 행을 만들고(없으면) 잠근다. 이미 발송이 시작된 달이면(DELIVERING, COMPLETED) 재계산을 거절하는
	 * 409 비즈니스 예외(RECAP_ALREADY_DELIVERED)를 던진다.
	 * 잠금은 호출한 트랜잭션이 끝날 때까지 유지되므로, 그동안 발송 쪽이 상태를 바꾸려 하면 기다린다.
	 */
	void lockForRecalculation(String targetMonth);

	/**
	 * 해당 월의 outbox를 지우고, 그 달에 리캡이 있는 사용자마다 PENDING 행을 한 번에 만든다.
	 * 발행 행은 CALCULATED 상태, 새 발송 대상 수, 새 갱신 시각으로 바꾼다.
	 * 리캡을 이미 저장한 뒤에 불러야 한다(저장된 리캡에서 사용자를 뽑는다).
	 *
	 * @return 만든 outbox 행 수(= 발송 대상 수)
	 */
	int replaceOutbox(String targetMonth);
}
