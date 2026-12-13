package com._42195km.msa.userrecapservice.domain.model;

/**
 * 한 달치 리캡 발행(RecapPublication)의 진행 단계. 앞으로만 나아가고, 계산 단계(CALCULATED)로만 되돌릴 수 있다(재계산).
 * 이번 단계에서는 계산 배치가 CALCULATED만 기록한다. 나머지는 파일 배치와 발송 배치가 이어서 쓴다.
 */
public enum PublicationStatus {
	/** 리캡 계산이 끝나고 발송 대상(outbox)이 만들어졌다. 다시 계산해도 된다 */
	CALCULATED,
	/** 사용자별 리캡 파일이 모두 준비됐다 */
	FILES_READY,
	/** 메일 발송이 시작됐다. 이 뒤로는 재계산할 수 없다 */
	DELIVERING,
	/** 발송이 모두 끝났다. 재계산할 수 없다 */
	COMPLETED;

	/**
	 * 발송이 시작됐는지. 시작된 뒤에 다시 계산하면 사용자가 받은 메일과 저장된 리캡이 달라지므로 재계산을 막는 기준이다.
	 * (FILES_READY는 아직 메일이 나가지 않았으므로 재계산할 수 있다. 이때는 파일도 다시 만들어야 한다.)
	 */
	public boolean isDeliveryStarted() {
		return this == DELIVERING || this == COMPLETED;
	}
}
