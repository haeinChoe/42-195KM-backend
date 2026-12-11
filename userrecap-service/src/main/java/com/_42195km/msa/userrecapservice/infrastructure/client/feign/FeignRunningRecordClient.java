package com._42195km.msa.userrecapservice.infrastructure.client.feign;

import java.time.LocalDateTime;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import com._42195km.msa.common.api.ApiResponse;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;

// url을 고정하지 않고 서비스 이름으로 찾는다 (Eureka)
@FeignClient(name = "runningrecord-service")
public interface FeignRunningRecordClient {
	// 게이트웨이를 거치지 않는 서비스 간 호출이라 권한 헤더를 직접 넣는다
	@GetMapping(value = "/api/v1/app/running-records", headers = "X-User-Role=MASTER")
	ApiResponse<RunningRecordPage> findRunningRecords(
		@RequestParam(name = "startDate")
		@DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startDate,
		@RequestParam(name = "endDate")
		@DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endDate,
		@RequestParam(name = "page") int page,
		@RequestParam(name = "size") int size
	);
}
