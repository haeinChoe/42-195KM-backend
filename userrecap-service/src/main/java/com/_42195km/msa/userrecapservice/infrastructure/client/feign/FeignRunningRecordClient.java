package com._42195km.msa.userrecapservice.infrastructure.client.feign;

import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import com._42195km.msa.common.api.ApiResponse;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;

// 주소는 설정의 services.running-record.url 에서 읽는다 (AWS에서는 ECS Service Connect 이름)
@FeignClient(name = "runningrecord-service", url = "${services.running-record.url}")
public interface FeignRunningRecordClient {
	// 게이트웨이를 거치지 않는 서비스 간 호출이라 권한 헤더를 직접 넣는다
	@GetMapping(value = "/api/v1/app/running-records", headers = "X-User-Role=MASTER")
	ApiResponse<RunningRecordPage> findRunningRecords(
		@RequestParam(name = "startDate")
		@DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startDate,
		@RequestParam(name = "endDate")
		@DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endDate,
		// null이면 쿼리 문자열에서 빠진다 (첫 요청)
		@RequestParam(name = "lastCreatedAt", required = false)
		@DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime lastCreatedAt,
		@RequestParam(name = "lastId", required = false) UUID lastId,
		@RequestParam(name = "size") int size
	);
}
