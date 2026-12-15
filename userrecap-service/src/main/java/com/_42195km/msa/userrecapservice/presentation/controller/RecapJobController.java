package com._42195km.msa.userrecapservice.presentation.controller;

import java.net.URI;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com._42195km.msa.common.aop.CheckPermission;
import com._42195km.msa.common.api.ApiResponse;
import com._42195km.msa.common.controller.BaseController;
import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.presentation.dto.request.StartRecapDeliveryJobRequestDto;
import com._42195km.msa.userrecapservice.presentation.dto.request.StartRecapJobRequestDto;
import com._42195km.msa.userrecapservice.presentation.dto.response.RecapJobAcceptedResponseDto;
import com._42195km.msa.userrecapservice.presentation.dto.response.RecapJobExecutionResponseDto;

import lombok.RequiredArgsConstructor;

/** 월간 리캡 작업(계산, 파일)을 시작하고 진행 상황을 읽는다. MASTER 전용이다. */
@RestController
@RequestMapping("/api/v1/app/userRecaps/jobs")
@RequiredArgsConstructor
public class RecapJobController extends BaseController {
	private final RecapJobService recapJobService;

	@PostMapping
	@CheckPermission(roles = {"MASTER"})
	public ResponseEntity<ApiResponse<RecapJobAcceptedResponseDto>> startRecapJob(
		@RequestBody StartRecapJobRequestDto dto
	) {
		RecapJobExecutionInfo info = recapJobService.start(dto.targetMonth());
		// 작업은 아직 돌고 있으므로 200이 아니라 202로 답하고, 상태를 읽을 위치를 Location으로 알려 준다.
		// 상대 경로로 주는 이유: 서비스가 보는 호스트 이름은 게이트웨이 바깥의 호출자에게 의미가 없기 때문이다.
		return ResponseEntity
			.accepted()
			.location(URI.create("/api/v1/app/userRecaps/jobs/" + info.jobExecutionId()))
			.body(ApiResponse.<RecapJobAcceptedResponseDto>builder()
				.code(UserRecapServiceCode.RECAP_JOB_ACCEPTED.getCode())
				.message(UserRecapServiceCode.RECAP_JOB_ACCEPTED.getMessage())
				.status(UserRecapServiceCode.RECAP_JOB_ACCEPTED.getStatus())
				.data(RecapJobAcceptedResponseDto.from(info))
				.build());
	}

	/**
	 * 리캡 파일 작업(2단계)을 시작한다. 계산이 끝난 달만 대상이며, 요청 본문과 응답 모양은 계산 작업 시작과 같다.
	 * POST /jobs는 계산 작업 시작이고 이 경로(/jobs/files)가 파일 작업 시작이다. 상태 조회(GET /jobs/{id})는 두 작업이 함께 쓴다.
	 */
	@PostMapping("/files")
	@CheckPermission(roles = {"MASTER"})
	public ResponseEntity<ApiResponse<RecapJobAcceptedResponseDto>> startRecapFileJob(
		@RequestBody StartRecapJobRequestDto dto
	) {
		RecapJobExecutionInfo info = recapJobService.startFileJob(dto.targetMonth());
		return ResponseEntity
			.accepted()
			.location(URI.create("/api/v1/app/userRecaps/jobs/" + info.jobExecutionId()))
			.body(ApiResponse.<RecapJobAcceptedResponseDto>builder()
				.code(UserRecapServiceCode.RECAP_FILE_JOB_ACCEPTED.getCode())
				.message(UserRecapServiceCode.RECAP_FILE_JOB_ACCEPTED.getMessage())
				.status(UserRecapServiceCode.RECAP_FILE_JOB_ACCEPTED.getStatus())
				.data(RecapJobAcceptedResponseDto.from(info))
				.build());
	}

	/** 리캡 메일 발송 작업(3단계)을 시작한다. 파일 준비가 끝난(FILES_READY) 달이나 재발송(DELIVERING)만 대상이다. */
	@PostMapping("/deliveries")
	@CheckPermission(roles = {"MASTER"})
	public ResponseEntity<ApiResponse<RecapJobAcceptedResponseDto>> startRecapDeliveryJob(
		@RequestBody StartRecapDeliveryJobRequestDto dto
	) {
		RecapJobExecutionInfo info = recapJobService.startDeliveryJob(dto.targetMonth(), dto.isRetryFailed());
		return ResponseEntity
			.accepted()
			.location(URI.create("/api/v1/app/userRecaps/jobs/" + info.jobExecutionId()))
			.body(ApiResponse.<RecapJobAcceptedResponseDto>builder()
				.code(UserRecapServiceCode.RECAP_DELIVERY_JOB_ACCEPTED.getCode())
				.message(UserRecapServiceCode.RECAP_DELIVERY_JOB_ACCEPTED.getMessage())
				.status(UserRecapServiceCode.RECAP_DELIVERY_JOB_ACCEPTED.getStatus())
				.data(RecapJobAcceptedResponseDto.from(info))
				.build());
	}

	@GetMapping("/{jobExecutionId}")
	@CheckPermission(roles = {"MASTER"})
	public ResponseEntity<ApiResponse<RecapJobExecutionResponseDto>> getRecapJobExecution(
		@PathVariable(name = "jobExecutionId") long jobExecutionId
	) {
		return createOkResponseEntity(
			RecapJobExecutionResponseDto.from(recapJobService.get(jobExecutionId)),
			UserRecapServiceCode.RECAP_JOB_GET_SUCCESS);
	}
}
