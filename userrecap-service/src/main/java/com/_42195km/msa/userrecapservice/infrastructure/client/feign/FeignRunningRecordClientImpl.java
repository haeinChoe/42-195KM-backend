package com._42195km.msa.userrecapservice.infrastructure.client.feign;

import java.time.LocalDateTime;

import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class FeignRunningRecordClientImpl implements RunningRecordClient {

	private final FeignRunningRecordClient feignRunningRecordClient;

	@Override
	public RunningRecordPage findRunningRecords(
		LocalDateTime startDate, LocalDateTime endDate, int page, int size
	) {
		return feignRunningRecordClient.findRunningRecords(startDate, endDate, page, size).data();
	}
}
