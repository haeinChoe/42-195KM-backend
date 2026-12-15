package com._42195km.msa.userrecapservice.infrastructure.job.launching;

import java.time.Clock;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.application.service.TargetMonth;
import com._42195km.msa.userrecapservice.infrastructure.job.config.PeriodicRecapJobConfig;
import com._42195km.msa.userrecapservice.infrastructure.job.config.RecapDeliveryJobConfig;
import com._42195km.msa.userrecapservice.infrastructure.job.config.RecapFileJobConfig;
import com._42195km.msa.userrecapservice.infrastructure.job.scheduling.RecapJobScheduler;

import lombok.extern.slf4j.Slf4j;

/**
 * ECS RunTask에서 {@code RECAP_BATCH_JOB} 환경 변수가 주어졌을 때 웹 서버 없이 지정된 배치 1개만 동기 실행하고 종료한다.
 * Step Functions가 exit code로 성공(0)/실패(1)를 판정한다.
 */
@Slf4j
@Component
@ConditionalOnExpression("T(org.springframework.util.StringUtils).hasText('${recap.batch.job:}')")
public class RecapBatchCliRunner implements ApplicationRunner, ExitCodeGenerator {

	private final JobLauncher jobLauncher;
	private final Job recapJob;
	private final Job recapFileJob;
	private final Job recapDeliveryJob;
	private final Clock clock;
	private final String jobName;
	private final String configuredTargetMonth;
	private final boolean retryFailed;

	private int exitCode = 1;

	public RecapBatchCliRunner(
		JobLauncher jobLauncher,
		@Qualifier("recapJob") Job recapJob,
		@Qualifier("recapFileJob") Job recapFileJob,
		@Qualifier("recapDeliveryJob") Job recapDeliveryJob,
		Clock recapClock,
		@Value("${recap.batch.job}") String jobName,
		@Value("${recap.batch.target-month:}") String configuredTargetMonth,
		@Value("${recap.batch.retry-failed:false}") boolean retryFailed
	) {
		this.jobLauncher = jobLauncher;
		this.recapJob = recapJob;
		this.recapFileJob = recapFileJob;
		this.recapDeliveryJob = recapDeliveryJob;
		this.clock = recapClock;
		this.jobName = jobName.trim();
		this.configuredTargetMonth = configuredTargetMonth == null ? "" : configuredTargetMonth.trim();
		this.retryFailed = retryFailed;
	}

	@Override
	public void run(ApplicationArguments args) {
		try {
			Job targetJob = resolveJob(jobName);
			String month = configuredTargetMonth.isEmpty()
				? RecapJobScheduler.targetMonthOf(clock)
				: TargetMonth.validate(configuredTargetMonth);
			JobParametersBuilder builder = new JobParametersBuilder()
				.addString("targetMonth", month)
				.addLong("time", System.currentTimeMillis());
			if (RecapDeliveryJobConfig.JOB_NAME.equals(jobName)) {
				builder.addString("retryFailed", Boolean.toString(retryFailed));
			}
			JobParameters parameters = builder.toJobParameters();
			log.info("단독 배치 실행 시작: job={}, targetMonth={}, retryFailed={}", jobName, month, retryFailed);
			JobExecution execution = jobLauncher.run(targetJob, parameters);
			log.info("단독 배치 실행 종료: job={}, jobExecutionId={}, status={}",
				jobName, execution.getId(), execution.getStatus());
			this.exitCode = execution.getStatus() == BatchStatus.COMPLETED ? 0 : 1;
		} catch (Exception e) {
			log.error("단독 배치 실행 실패: job={}", jobName, e);
			this.exitCode = 1;
		}
	}

	@Override
	public int getExitCode() {
		return exitCode;
	}

	private Job resolveJob(String name) {
		return switch (name) {
			case PeriodicRecapJobConfig.JOB_NAME -> recapJob;
			case RecapFileJobConfig.JOB_NAME -> recapFileJob;
			case RecapDeliveryJobConfig.JOB_NAME -> recapDeliveryJob;
			default -> throw new IllegalArgumentException("알 수 없는 배치 잡 이름입니다: " + name);
		};
	}
}
