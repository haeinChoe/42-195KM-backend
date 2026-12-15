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
	 * 모든 사용자의 리캡 파일이 올라갔으면 발행을 FILES_READY로 바꾼다. 파일 배치의 마지막 단계가 부른다.
	 *
	 * <p>발행 행을 잠근 뒤 판단하므로 재계산과 겹치지 않는다. 재계산은 같은 행을 잠그고 상태를 CALCULATED로 되돌리면서
	 * outbox를 새 행(파일 미표시)으로 바꾸는데, 이 메서드는 그 앞에서 끝나거나(재계산이 기다린다) 그 뒤에 실행되어
	 * 새 행이 아직 표시되지 않은 것을 보고 거절한다. 그래서 낡은 파일이 올라간 채 FILES_READY가 되는 일이 없다.</p>
	 *
	 * <ul>
	 *   <li>발행이 없으면 409 비즈니스 예외(RECAP_NOT_CALCULATED)</li>
	 *   <li>발송이 시작됐으면 409 비즈니스 예외(RECAP_DELIVERY_ALREADY_STARTED)</li>
	 *   <li>이미 FILES_READY이면 아무것도 하지 않는다</li>
	 *   <li>CALCULATED인데 파일을 올리지 못한 outbox 행이 남았으면 IllegalStateException(남은 수를 메시지에 담는다)</li>
	 * </ul>
	 */
	void markFilesReady(String targetMonth);

	/**
	 * 해당 월의 outbox를 지우고, 그 달에 리캡이 있는 사용자마다 PENDING 행을 한 번에 만든다.
	 * 발행 행은 CALCULATED 상태, 새 발송 대상 수, 새 갱신 시각으로 바꾼다.
	 * 리캡을 이미 저장한 뒤에 불러야 한다(저장된 리캡에서 사용자를 뽑는다).
	 *
	 * @return 만든 outbox 행 수(= 발송 대상 수)
	 */
	int replaceOutbox(String targetMonth);

	/**
	 * 메일 발송 시작을 위해 발행을 잠그고 상태를 확인/전환한다.
	 * FILES_READY이면 DELIVERING으로 바꾸고, 이미 DELIVERING이면 그대로 둔다.
	 *
	 * @return 발행 id
	 */
	long startDelivery(String targetMonth);

	/**
	 * 발송 작업 마지막 단계: 발행을 잠그고 PENDING과 FAILED가 모두 0일 때만 COMPLETED로 바꾼다.
	 * 하나라도 남아 있으면 DELIVERING으로 둔 채 IllegalStateException을 던져 잡을 FAILED로 끝낸다.
	 */
	void completeDelivery(String targetMonth);
}
