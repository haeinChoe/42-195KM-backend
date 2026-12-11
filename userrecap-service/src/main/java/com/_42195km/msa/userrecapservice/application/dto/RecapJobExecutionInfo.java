package com._42195km.msa.userrecapservice.application.dto;

import java.time.LocalDateTime;
import java.util.List;

/** 리캡 작업 실행 한 건의 상태. Spring Batch의 JobExecution/StepExecution에서 필요한 값만 옮겨 담는다. */
public record RecapJobExecutionInfo(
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
	List<String> failureMessages,
	List<StepInfo> steps
) {

	/** 모든 step의 읽은 건수 합 */
	public long readCount() {
		return steps.stream().mapToLong(StepInfo::readCount).sum();
	}

	/** 모든 step의 쓴 건수 합 */
	public long writeCount() {
		return steps.stream().mapToLong(StepInfo::writeCount).sum();
	}

	/** 모든 step의 read, write, process skip 합 */
	public long skipCount() {
		return steps.stream()
			.mapToLong(s -> s.readSkipCount() + s.writeSkipCount() + s.processSkipCount())
			.sum();
	}

	public record StepInfo(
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
	}
}
