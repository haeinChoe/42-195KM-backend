package com._42195km.msa.userrecapservice.presentation.dto.response;

import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;

/** 작업 시작 요청에 대한 응답. 시작한 직후의 상태이며 아직 끝나지 않았다. */
public record RecapJobAcceptedResponseDto(
	long jobExecutionId,
	long jobInstanceId,
	String jobName,
	String targetMonth,
	String status
) {
	public static RecapJobAcceptedResponseDto from(RecapJobExecutionInfo info) {
		return new RecapJobAcceptedResponseDto(
			info.jobExecutionId(),
			info.jobInstanceId(),
			info.jobName(),
			info.targetMonth(),
			info.status()
		);
	}
}
