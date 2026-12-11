package com._42195km.msa.auth.presentation.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com._42195km.msa.auth.application.dto.request.BlackListRequestDto;
import com._42195km.msa.auth.application.dto.request.RefreshTokenRequestDto;
import com._42195km.msa.auth.application.dto.request.UserLogInRequestDto;
import com._42195km.msa.auth.application.dto.response.AccessTokenReissueResponseDto;
import com._42195km.msa.auth.application.dto.response.UserLogInResponseDto;
import com._42195km.msa.auth.application.service.AuthServiceImpl;
import com._42195km.msa.auth.application.success.AuthSuccessCode;
import com._42195km.msa.auth.presentation.dto.request.TokenRequestDto;
import com._42195km.msa.auth.presentation.dto.response.ValidateTokenResponse;
import com._42195km.msa.common.api.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
@Slf4j
public class AuthController {

	private final AuthServiceImpl authServiceimpl;

	@PostMapping("/v1/auth/login")
	@Operation(summary = "로그인", description = "토큰은 응답 본문과 응답 헤더(Authorization, Refresh-Token)로 함께 내려간다.")
	// 이 파일은 common의 ApiResponse를 쓰고 있어 swagger의 ApiResponse는 전체 이름으로 쓴다
	@io.swagger.v3.oas.annotations.responses.ApiResponse(
		responseCode = "200",
		description = "로그인 성공",
		headers = {
			@Header(name = "Authorization", description = "액세스 토큰. 'Bearer ' 접두사가 붙어 있고, 이후 요청의 Authorization 헤더에 그대로 넣는다.",
				schema = @Schema(type = "string")),
			@Header(name = "Refresh-Token", description = "리프레시 토큰 (접두사 없음)",
				schema = @Schema(type = "string"))
		}
	)
	public ResponseEntity<ApiResponse<UserLogInResponseDto>> logIn(
		@RequestBody @Valid UserLogInRequestDto userLogInRequestDto,
		HttpServletResponse response
	) {

		UserLogInResponseDto userLogInResponseDto = authServiceimpl.logIn(userLogInRequestDto);

		response.setHeader("Authorization", userLogInResponseDto.getAccessToken());
		response.setHeader("Refresh-Token", userLogInResponseDto.getRefreshToken());
		response.setContentType("application/json");

		return ResponseEntity.ok(
			ApiResponse
				.<UserLogInResponseDto>builder()
				.status(AuthSuccessCode.LOGIN_SUCCESS.getStatus())
				.code(AuthSuccessCode.LOGIN_SUCCESS.getCode())
				.message(AuthSuccessCode.LOGIN_SUCCESS.getMessage())
				.data(userLogInResponseDto)
				.build()
		);
	}

	@PostMapping("/v1/auth/refresh")
	public ResponseEntity<ApiResponse<AccessTokenReissueResponseDto>> refreshAccessToken(
		@RequestBody @Valid RefreshTokenRequestDto refreshTokenRequestDto
	) {
		AccessTokenReissueResponseDto accessTokenReissueResponseDto
			= authServiceimpl.refresh(refreshTokenRequestDto);

		return ResponseEntity
			.ok(
				ApiResponse
					.<AccessTokenReissueResponseDto>builder()
					.status(AuthSuccessCode.REFRESH_SUCCESS.getStatus())
					.code(AuthSuccessCode.REFRESH_SUCCESS.getCode())
					.message(AuthSuccessCode.REFRESH_SUCCESS.getMessage())
					.data(accessTokenReissueResponseDto)
					.build()
			);
	}

	@PostMapping("/v1/auth/logout")
	public ResponseEntity<ApiResponse<Void>> logout(@RequestParam UUID userId) {

		authServiceimpl.logOut(userId);

		return ResponseEntity
			.ok(
				ApiResponse
					.<Void>builder()
					.status(AuthSuccessCode.LOGOUT_SUCCESS.getStatus())
					.code(AuthSuccessCode.LOGOUT_SUCCESS.getCode())
					.message(AuthSuccessCode.LOGOUT_SUCCESS.getMessage())
					.data(null)
					.build()
			);
	}

	@PostMapping("/v1/auth/blacklist")
	public ResponseEntity<ApiResponse<Void>> blackList(
		@RequestBody @Valid BlackListRequestDto blackListRequestDto
	) {

		authServiceimpl.blackList(blackListRequestDto);

		return ResponseEntity
			.ok(
				ApiResponse
					.<Void>builder()
					.status(AuthSuccessCode.BLACK_LIST_SUCCESS.getStatus())
					.code(AuthSuccessCode.BLACK_LIST_SUCCESS.getCode())
					.message(AuthSuccessCode.BLACK_LIST_SUCCESS.getMessage())
					.data(null)
					.build()
			);
	}

	@PostMapping("/v1/auth/validate-token")
	public ResponseEntity<ApiResponse<ValidateTokenResponse>> validateToken(
		@RequestBody @Valid TokenRequestDto tokenRequestDto
	) {

		ValidateTokenResponse validateTokenResponse = authServiceimpl.validateToken(tokenRequestDto);

		return ResponseEntity
			.ok(
				ApiResponse
					.<ValidateTokenResponse>builder()
					.status(AuthSuccessCode.VALIDATE_TOKEN_SUCCESS.getStatus())
					.code(AuthSuccessCode.VALIDATE_TOKEN_SUCCESS.getCode())
					.message(AuthSuccessCode.VALIDATE_TOKEN_SUCCESS.getMessage())
					.data(validateTokenResponse)
					.build()
			);
	}

}
