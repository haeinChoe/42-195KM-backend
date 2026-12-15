package com._42195km.msa.userrecapservice.presentation.dto.request;

/**
 * 리캡 메일 발송 배치 시작 요청.
 *
 * @param targetMonth 발송할 월 (yyyy-MM)
 * @param retryFailed 이전 발송에서 FAILED로 남은 대상까지 다시 보낼지 여부 (기본 false)
 */
public record StartRecapDeliveryJobRequestDto(String targetMonth, Boolean retryFailed) {

	public boolean isRetryFailed() {
		return Boolean.TRUE.equals(retryFailed);
	}
}
