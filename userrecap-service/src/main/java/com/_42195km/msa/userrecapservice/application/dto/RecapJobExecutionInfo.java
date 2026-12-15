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

	/** 모든 step의 읽은 건수 합 (파티션 워커 step은 매니저 step이 이미 합산했으므로 뺀다) */
	public long readCount() {
		return countedSteps().mapToLong(StepInfo::readCount).sum();
	}

	/** 모든 step의 쓴 건수 합 (파티션 워커 step은 뺀다) */
	public long writeCount() {
		return countedSteps().mapToLong(StepInfo::writeCount).sum();
	}

	/** 모든 step의 read, write, process skip 합 (파티션 워커 step은 뺀다) */
	public long skipCount() {
		return countedSteps()
			.mapToLong(s -> s.readSkipCount() + s.writeSkipCount() + s.processSkipCount())
			.sum();
	}

	/**
	 * 파티션을 쓰는 잡(recapFileJob)은 워커 step 실행("recapFileWorkerStep:partition0" 등)도 steps에 나온다.
	 * 매니저 step(recapFileUploadStep)의 카운트가 워커들의 합이므로 둘을 다 더하면 두 배가 된다. 워커 step은 이름에 ':'가 있다.
	 */
	private java.util.stream.Stream<StepInfo> countedSteps() {
		return steps.stream().filter(s -> !s.stepName().contains(":"));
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
