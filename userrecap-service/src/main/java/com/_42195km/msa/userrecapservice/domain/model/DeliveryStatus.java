package com._42195km.msa.userrecapservice.domain.model;

/** 사용자 한 명에게 보낼 메일(RecapDeliveryOutbox 한 행)의 발송 상태. 계산 배치는 PENDING으로만 만든다. */
public enum DeliveryStatus {
	/** 아직 보내지 않았다 */
	PENDING,
	SENT,
	/** 재시도 횟수를 넘겨도 보내지 못했다 */
	FAILED,
	/** 보내지 않기로 했다(수신 거부, 이메일 없음 등) */
	SKIPPED
}
