package com._42195km.msa.userrecapservice.infrastructure.client.feign;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import com._42195km.msa.common.api.ApiResponse;

/** user-service의 내부 이메일 일괄 조회 API 호출용 Feign 클라이언트 */
@FeignClient(name = "user-service", url = "${services.user.url}")
public interface FeignUserEmailClient {

	@PostMapping("/internal/users/emails")
	ApiResponse<Map<UUID, String>> getEmails(@RequestBody UserEmailBatchRequest request);

	record UserEmailBatchRequest(List<UUID> userIds) {
	}
}
