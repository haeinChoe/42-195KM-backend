package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

/**
 * 서버가 배치 도중 죽어 STARTED로 남은 실행이, 서버가 다시 뜰 때(ApplicationReadyEvent) FAILED로 정리되고
 * 그 달을 다시 실행할 수 있는지 확인한다. 죽은 서버는 JobRepository로 "STARTED인 채 끝나지 않은 기록"을 만들어 흉내 낸다
 * (실제로 컨테이너를 kill해서 확인한 결과는 인수인계 보고서에 있다).
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class StaleRecapJobCleanerTest {

	private static final String MONTH = "2025-03";

	@Autowired
	private JobRepository jobRepository;

	@Autowired
	private JobExplorer jobExplorer;

	@Autowired
	private RecapJobService recapJobService;

	@Autowired
	private ConfigurableApplicationContext applicationContext;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	@Test
	@DisplayName("죽은 서버가 남긴 STARTED 실행은 그 달을 계속 409로 막고, 서버가 다시 뜨면 FAILED로 정리돼 다시 실행할 수 있다")
	void startedExecutionLeftByDeadServerIsCleanedUpOnStartup() throws Exception {
		JobExecution dead = deadExecution(MONTH, BatchStatus.STARTED, BatchStatus.STARTED);

		// 정리 전: 실행 기록이 STARTED라서 새 실행을 시작할 수 없다 (이것이 고치려는 문제)
		assertThatThrownBy(() -> recapJobService.start(MONTH))
			.isInstanceOfSatisfying(CustomBusinessException.class,
				e -> assertThat(e.getCode()).isEqualTo(UserRecapServiceCode.RECAP_JOB_ALREADY_RUNNING));

		publishApplicationReady();

		JobExecution cleaned = jobExplorer.getJobExecution(dead.getId());
		assertThat(cleaned.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(cleaned.getEndTime()).isNotNull();
		assertThat(cleaned.getExitStatus().getExitCode()).isEqualTo("FAILED");
		// 원인을 알 수 있게 이유가 남는다
		assertThat(cleaned.getExitStatus().getExitDescription()).contains("비정상 종료", "STARTED");
		StepExecution step = cleaned.getStepExecutions().iterator().next();
		assertThat(step.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(step.getEndTime()).isNotNull();
		assertThat(step.getExitStatus().getExitCode()).isEqualTo("FAILED");
		// 상태 조회 API가 failureMessages로 보여 주는 첫 줄이 이유가 된다
		assertThat(recapJobService.get(dead.getId()).failureMessages().get(0)).contains("비정상 종료");

		// 정리 후: 같은 달을 다시 시작해 끝까지 실행할 수 있다
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt()))
			.thenReturn(new RunningRecordPage(List.of(record()), true));
		RecapJobExecutionInfo rerun = recapJobService.start(MONTH);
		Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
			assertThat(recapJobService.get(rerun.jobExecutionId()).status()).isEqualTo("COMPLETED"));
		assertThat(jdbcTemplate.queryForObject(
			"select count(*) from p_recap where target_month = ?", Integer.class, MONTH)).isEqualTo(2);
	}

	@Test
	@DisplayName("스레드 풀 대기열에서 시작도 못 한 STARTING 실행(단계 기록 없음)도 정리한다")
	void startingExecutionWithoutStepsIsCleanedUp() throws Exception {
		JobExecution queued = jobRepository.createJobExecution("recapJob", parameters(MONTH));
		assertThat(queued.getStatus()).isEqualTo(BatchStatus.STARTING);

		publishApplicationReady();

		assertThat(jobExplorer.getJobExecution(queued.getId()).getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(jobExplorer.findRunningJobExecutions("recapJob")).isEmpty();
	}

	@Test
	@DisplayName("이미 끝난 실행(COMPLETED, FAILED)과 다른 잡의 실행은 건드리지 않는다")
	void leavesFinishedAndOtherJobExecutionsAlone() throws Exception {
		JobExecution completed = deadExecution("2025-01", BatchStatus.COMPLETED, BatchStatus.COMPLETED);
		JobExecution failed = deadExecution("2025-02", BatchStatus.FAILED, BatchStatus.FAILED);
		JobExecution otherJob = jobRepository.createJobExecution("otherJob", parameters(MONTH));
		otherJob.setStatus(BatchStatus.STARTED);
		otherJob.setStartTime(LocalDateTime.now());
		jobRepository.update(otherJob);

		publishApplicationReady();

		assertThat(jobExplorer.getJobExecution(completed.getId()).getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(jobExplorer.getJobExecution(failed.getId()).getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(jobExplorer.getJobExecution(otherJob.getId()).getStatus()).isEqualTo(BatchStatus.STARTED);
		assertThat(jobExplorer.getJobExecution(otherJob.getId()).getEndTime()).isNull();
	}

	/** 서버가 뜬 직후와 같은 이벤트를 보낸다. 정리는 이 이벤트를 듣고 실행된다 */
	private void publishApplicationReady() {
		applicationContext.publishEvent(new ApplicationReadyEvent(
			new SpringApplication(), new String[0], applicationContext, Duration.ofSeconds(1)));
	}

	/** 실행 기록과 단계 기록이 주어진 상태로 DB에 남아 있고, 끝난 시각은 없는(죽은 서버가 남긴 것과 같은) 실행을 만든다 */
	private JobExecution deadExecution(String month, BatchStatus jobStatus, BatchStatus stepStatus) throws Exception {
		JobExecution execution = jobRepository.createJobExecution("recapJob", parameters(month));
		execution.setStatus(jobStatus);
		execution.setStartTime(LocalDateTime.now().minusMinutes(5));
		StepExecution step = new StepExecution("apiCallStep", execution);
		step.setStatus(stepStatus);
		step.setStartTime(LocalDateTime.now().minusMinutes(5));
		jobRepository.add(step);
		if (!jobStatus.isRunning()) {
			// 정상적으로 끝난 실행처럼 끝난 시각을 둔다
			execution.setEndTime(LocalDateTime.now().minusMinutes(4));
			step.setEndTime(LocalDateTime.now().minusMinutes(4));
			jobRepository.update(step);
		}
		jobRepository.update(execution);
		return execution;
	}

	private JobParameters parameters(String month) {
		return new JobParametersBuilder()
			.addString("targetMonth", month)
			.addLong("time", System.nanoTime())
			.toJobParameters();
	}

	private GetRunningRecordAppResponseDto record() {
		return GetRunningRecordAppResponseDto.builder()
			.id(UUID.randomUUID())
			.userId(UUID.randomUUID())
			.distance(5.0)
			.pace(5.0)
			.duration(Duration.ofMinutes(25))
			.createdAt(LocalDateTime.parse("2025-03-02T07:00"))
			.build();
	}
}
