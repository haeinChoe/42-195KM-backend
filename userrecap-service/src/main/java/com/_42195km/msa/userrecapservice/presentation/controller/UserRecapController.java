package com._42195km.msa.userrecapservice.presentation.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com._42195km.msa.common.api.ApiResponse;
import com._42195km.msa.common.controller.BaseController;
import com._42195km.msa.common.resolver.UserInfo;
import com._42195km.msa.common.resolver.UserInfoDto;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.UserRecapService;
import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.presentation.dto.response.RecapMonthsResponseDto;
import com._42195km.msa.userrecapservice.presentation.dto.response.UserRecapResponseDto;

import lombok.RequiredArgsConstructor;

/** 계산된 월간 리캡 조회. 요청자는 게이트웨이가 넣어 주는 X-User-Id / X-User-Role 헤더로 알아낸다. */
@RestController
@RequestMapping("/api/v1/userRecaps")
@RequiredArgsConstructor
public class UserRecapController extends BaseController {
	private final UserRecapService userRecapService;

	@GetMapping("/{userId}")
	public ResponseEntity<ApiResponse<UserRecapResponseDto>> getUserRecap(
		@PathVariable(name = "userId") UUID userId,
		// 필수 파라미터다. 누락은 GlobalExceptionHandler가 400 COM_014 envelope으로, 형식 오류는 서비스가 400 RECAP_INVALID_TARGET_MONTH로 답한다.
		@RequestParam(name = "targetMonth") String targetMonth,
		@UserInfo UserInfoDto requester
	) {
		List<Recap> recaps = userRecapService.getUserRecap(requester.userId(), requester.role(), userId, targetMonth);
		return createOkResponseEntity(
			UserRecapResponseDto.from(userId, recaps.get(0).getTargetMonth(), recaps),
			UserRecapServiceCode.USER_RECAP_GET_SUCCESS);
	}

	@GetMapping("/{userId}/months")
	public ResponseEntity<ApiResponse<RecapMonthsResponseDto>> getRecapMonths(
		@PathVariable(name = "userId") UUID userId,
		@UserInfo UserInfoDto requester
	) {
		return createOkResponseEntity(
			new RecapMonthsResponseDto(userRecapService.getRecapMonths(requester.userId(), requester.role(), userId)),
			UserRecapServiceCode.USER_RECAP_MONTHS_GET_SUCCESS);
	}
}
