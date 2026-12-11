package com._42195km.msa.userrecapservice.application.service.client;

import java.time.LocalDateTime;
import java.util.UUID;

import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;

public interface RunningRecordClient {
	/**
	 * startDate 이상, endDate 미만의 기록을 createdAt, id 순서로 최대 size건 조회한다.
	 * lastCreatedAt, lastId는 직전에 받은 마지막 기록(커서)이다. 첫 요청에는 둘 다 null.
	 */
	RunningRecordPage findRunningRecords(
		LocalDateTime startDate, LocalDateTime endDate, LocalDateTime lastCreatedAt, UUID lastId, int size
	);
}
