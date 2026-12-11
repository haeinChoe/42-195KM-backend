package com._42195km.msa.userrecapservice.application.service.client;

import java.time.LocalDateTime;

import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;

public interface RunningRecordClient {
	/** startDate 이상, endDate 미만의 기록을 페이지 단위로 조회한다. page는 0부터 */
	RunningRecordPage findRunningRecords(
		LocalDateTime startDate, LocalDateTime endDate, int page, int size
	);
}
