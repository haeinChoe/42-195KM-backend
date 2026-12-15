package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.boot.DefaultApplicationArguments;

import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;
import com._42195km.msa.userrecapservice.infrastructure.job.launching.RecapBatchCliRunner;

class RecapBatchCliRunnerTest {

	private static final Clock FIXED_CLOCK = Clock.fixed(
		Instant.parse("2026-11-30T15:05:00Z"), // 서울 시각 2026-12-01 00:05 -> 어제는 2026-11
		RecapTimeZone.SEOUL
	);

	@Test
	@DisplayName("targetMonth가 비어 있으면 서울 기준 어제가 속한 달을 자동 계산해 recapJob을 실행하고 COMPLETED면 0을 반환한다")
	void runsRecapJobWithDefaultPreviousMonthAndReturnsZero() throws Exception {
		JobLauncher launcher = mock(JobLauncher.class);
		Job recapJob = mock(Job.class);
		Job fileJob = mock(Job.class);
		Job deliveryJob = mock(Job.class);

		JobExecution completed = new JobExecution(1L);
		completed.setStatus(BatchStatus.COMPLETED);
		when(launcher.run(eq(recapJob), any())).thenReturn(completed);

		RecapBatchCliRunner runner = new RecapBatchCliRunner(
			launcher, recapJob, fileJob, deliveryJob, FIXED_CLOCK, "recapJob", "", false);
		runner.run(new DefaultApplicationArguments());

		ArgumentCaptor<JobParameters> paramsCaptor = ArgumentCaptor.forClass(JobParameters.class);
		verify(launcher).run(eq(recapJob), paramsCaptor.capture());
		assertThat(paramsCaptor.getValue().getString("targetMonth")).isEqualTo("2026-11");
		assertThat(runner.getExitCode()).isZero();
	}

	@Test
	@DisplayName("recapFileJob과 recapDeliveryJob은 각각 지정된 잡과 retryFailed 파라미터로 실행하고 FAILED면 1을 반환한다")
	void runsFileAndDeliveryJobsAndPropagatesFailureExitCode() throws Exception {
		JobLauncher launcher = mock(JobLauncher.class);
		Job recapJob = mock(Job.class);
		Job fileJob = mock(Job.class);
		Job deliveryJob = mock(Job.class);

		JobExecution completed = new JobExecution(2L);
		completed.setStatus(BatchStatus.COMPLETED);
		when(launcher.run(eq(fileJob), any())).thenReturn(completed);

		RecapBatchCliRunner fileRunner = new RecapBatchCliRunner(
			launcher, recapJob, fileJob, deliveryJob, FIXED_CLOCK, "recapFileJob", "2026-10", false);
		fileRunner.run(new DefaultApplicationArguments());
		assertThat(fileRunner.getExitCode()).isZero();

		JobExecution failed = new JobExecution(3L);
		failed.setStatus(BatchStatus.FAILED);
		when(launcher.run(eq(deliveryJob), any())).thenReturn(failed);

		RecapBatchCliRunner deliveryRunner = new RecapBatchCliRunner(
			launcher, recapJob, fileJob, deliveryJob, FIXED_CLOCK, "recapDeliveryJob", "2026-10", true);
		deliveryRunner.run(new DefaultApplicationArguments());

		ArgumentCaptor<JobParameters> paramsCaptor = ArgumentCaptor.forClass(JobParameters.class);
		verify(launcher).run(eq(deliveryJob), paramsCaptor.capture());
		assertThat(paramsCaptor.getValue().getString("targetMonth")).isEqualTo("2026-10");
		assertThat(paramsCaptor.getValue().getString("retryFailed")).isEqualTo("true");
		assertThat(deliveryRunner.getExitCode()).isEqualTo(1);
	}

	@Test
	@DisplayName("알 수 없는 잡 이름이나 잘못된 월이면 실행하지 않고 exitCode 1을 반환한다")
	void returnsExitCodeOneOnInvalidJobOrMonth() {
		JobLauncher launcher = mock(JobLauncher.class);
		Job job = mock(Job.class);

		RecapBatchCliRunner invalidJob = new RecapBatchCliRunner(
			launcher, job, job, job, FIXED_CLOCK, "unknownJob", "2026-10", false);
		invalidJob.run(new DefaultApplicationArguments());
		assertThat(invalidJob.getExitCode()).isEqualTo(1);

		RecapBatchCliRunner invalidMonth = new RecapBatchCliRunner(
			launcher, job, job, job, FIXED_CLOCK, "recapJob", "2026-13", false);
		invalidMonth.run(new DefaultApplicationArguments());
		assertThat(invalidMonth.getExitCode()).isEqualTo(1);

		verifyNoInteractions(launcher);
	}
}
