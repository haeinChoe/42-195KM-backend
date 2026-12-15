package com._42195km.msa.userrecapservice.application.service;

import java.util.Optional;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.domain.model.PublicationStatus;
import com._42195km.msa.userrecapservice.domain.model.RecapPublication;

/**
 * 그 달의 리캡 메일 발송을 시작해도 되는 발행 상태인지 판단한다.
 * 실행 요청(즉시 409 응답)과 배치 첫 단계(잠금 후 재확인)가 같은 규칙을 쓴다.
 */
public final class RecapDeliveryJobGuard {

	private RecapDeliveryJobGuard() {
	}

	/**
	 * 허용: FILES_READY(최초 발송), DELIVERING(중단 복구·실패 건 재발송).
	 * 거절: 발행 없음(RECAP_NOT_CALCULATED), CALCULATED(RECAP_FILES_NOT_READY), COMPLETED(RECAP_DELIVERY_ALREADY_COMPLETED).
	 */
	public static RecapPublication requireDeliverable(Optional<RecapPublication> publication) {
		RecapPublication found = publication
			.orElseThrow(() -> CustomBusinessException.from(UserRecapServiceCode.RECAP_NOT_CALCULATED));
		PublicationStatus status = found.getStatus();
		if (status == PublicationStatus.CALCULATED) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_FILES_NOT_READY);
		}
		if (status == PublicationStatus.COMPLETED) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_DELIVERY_ALREADY_COMPLETED);
		}
		if (!status.canDeliver()) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_FILES_NOT_READY);
		}
		return found;
	}
}
