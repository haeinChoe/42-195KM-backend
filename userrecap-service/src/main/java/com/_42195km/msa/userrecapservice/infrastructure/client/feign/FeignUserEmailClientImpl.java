package com._42195km.msa.userrecapservice.infrastructure.client.feign;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com._42195km.msa.common.api.ApiResponse;
import com._42195km.msa.userrecapservice.application.service.client.UserEmailClient;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class FeignUserEmailClientImpl implements UserEmailClient {

	private final FeignUserEmailClient feignUserEmailClient;

	@Override
	public Map<UUID, String> findEmailsByUserIds(Collection<UUID> userIds) {
		if (userIds == null || userIds.isEmpty()) {
			return Map.of();
		}
		ApiResponse<Map<UUID, String>> response = feignUserEmailClient.getEmails(
			new FeignUserEmailClient.UserEmailBatchRequest(List.copyOf(userIds)));
		if (response == null || response.data() == null) {
			return Map.of();
		}
		return response.data();
	}
}
