package com._42195km.msa.userrecapservice.presentation.dto.response;

import java.time.LocalDateTime;
import java.util.List;

import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo.StepInfo;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 작업 실행 한 건. 시각 값은 아직 없으면(시작 전, 실행 중) 필드를 생략한다. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RecapJobExecutionResponseDto(
	long jobExecutionId,
	long jobInstanceId,
	String jobName,
	String targetMonth,
	String status,
	String exitCode,
	String exitDescription,
	LocalDateTime createTime,
	LocalDateTime startTime,
	LocalDateTime endTime,
	LocalDateTime lastUpdated,
	long readCount,
	long writeCount,
	long skipCount,
	List<String> failureMessages,
	List<StepExecutionResponseDto> steps
) {
	public static RecapJobExecutionResponseDto from(RecapJobExecutionInfo info) {
		return new RecapJobExecutionResponseDto(
			info.jobExecutionId(),
			info.jobInstanceId(),
			info.jobName(),
			info.targetMonth(),
			info.status(),
			info.exitCode(),
			info.exitDescription(),
			info.createTime(),
			info.startTime(),
			info.endTime(),
			info.lastUpdated(),
			info.readCount(),
			info.writeCount(),
			info.skipCount(),
			info.failureMessages(),
			info.steps().stream().map(StepExecutionResponseDto::from).toList()
		);
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record StepExecutionResponseDto(
		String stepName,
		String status,
		String exitCode,
		String exitDescription,
		long readCount,
		long writeCount,
		long commitCount,
		long rollbackCount,
		long readSkipCount,
		long writeSkipCount,
		long processSkipCount,
		long filterCount,
		LocalDateTime startTime,
		LocalDateTime endTime
	) {
		static StepExecutionResponseDto from(StepInfo step) {
			return new StepExecutionResponseDto(
				step.stepName(),
				step.status(),
				step.exitCode(),
				step.exitDescription(),
				step.readCount(),
				step.writeCount(),
				step.commitCount(),
				step.rollbackCount(),
				step.readSkipCount(),
				step.writeSkipCount(),
				step.processSkipCount(),
				step.filterCount(),
				step.startTime(),
				step.endTime()
			);
		}
	}
}
