package com._42195km.msa.user.presentation.controller;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com._42195km.msa.common.api.ApiResponse;
import com._42195km.msa.user.application.dto.request.UserEmailBatchRequestDto;
import com._42195km.msa.user.application.service.UserService;
import com._42195km.msa.user.application.success.UserSuccessCode;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * 서비스 간 내부 통신 전용 API.
 * 게이트웨이는 /internal/** 과 /{service}/internal/** 경로를 외부에서 403으로 차단한다.
 */
@RestController
@RequestMapping("/internal/users")
@RequiredArgsConstructor
public class InternalUserController {

	private final UserService userService;

	@PostMapping("/emails")
	public ResponseEntity<ApiResponse<Map<UUID, String>>> getEmails(
		@RequestBody @Valid UserEmailBatchRequestDto request
	) {
		Map<UUID, String> emails = userService.getEmailsByUserIds(request.userIds());
		return ResponseEntity.ok(ApiResponse.<Map<UUID, String>>builder()
			.status(UserSuccessCode.FIND_USER_EMAILS_SUCCESS.getStatusCode().value())
			.code(UserSuccessCode.FIND_USER_EMAILS_SUCCESS.getCode())
			.message(UserSuccessCode.FIND_USER_EMAILS_SUCCESS.getMessage())
			.data(emails)
			.build());
	}
}
