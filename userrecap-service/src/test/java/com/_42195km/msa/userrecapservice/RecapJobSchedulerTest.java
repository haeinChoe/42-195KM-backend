package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.infrastructure.job.scheduling.RecapJobScheduler;

/**
 * 자정 스케줄러가 실행 API와 같은 "같은 월이 실행 중인지" 확인을 거치는지 확인한다.
 * 러닝 기록 API는 가짜(mock)로 바꾸고, 수동 실행이 "실행 중"인 상태를 만들려고 그 호출을 문(latch)으로 잡아 둔다.
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RecapJobSchedulerTest {

	/** 스케줄러가 자정에 계산하는 달(어제가 속한 달). 테스트가 자정을 넘기는 순간만 어긋난다 */
	private final String scheduledMonth = RecapJobScheduler.targetMonthOf(Clock.system(RecapTimeZone.SEOUL));
	private final CountDownLatch gate = new CountDownLatch(1);

	@Autowired
	private RecapJobScheduler scheduler;

	@Autowired
	private RecapJobService recapJobService;

	@Autowired
	private JobExplorer jobExplorer;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	/** 열린 채로 남은 작업이 끝나기를 기다린다 */
	@AfterEach
	void releaseAndWait() {
		gate.countDown();
		Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
			assertThat(jobExplorer.findRunningJobExecutions("recapJob")).isEmpty());
	}

	@Test
	@DisplayName("같은 달이 이미 실행 중이면 예약 실행은 새 작업을 만들지 않고 건너뛴다")
	void skipsWhenSameMonthIsAlreadyRunning() throws Exception {
		CountDownLatch entered = givenBlockedRunningRecords();
		RecapJobExecutionInfo manual = recapJobService.start(scheduledMonth);
		assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

		scheduler.runRecapJob();

		// 작업 실행 기록이 수동 실행 하나뿐이고, 러닝 기록 조회도 그 하나만 시작했다
		assertThat(jdbcTemplate.queryForObject(
			"select count(*) from batch_job_execution", Integer.class)).isEqualTo(1);
		assertThat(jobExplorer.findRunningJobExecutions("recapJob"))
			.extracting(e -> e.getId()).containsExactly(manual.jobExecutionId());
		verify(runningRecordClient, times(1))
			.findRunningRecords(any(), any(), any(), any(), anyInt());
	}

	@Test
	@DisplayName("다른 달이 실행 중이어도 예약 실행은 자기 달을 시작한다")
	void startsWhenOnlyOtherMonthIsRunning() throws Exception {
		CountDownLatch entered = givenBlockedRunningRecords();
		recapJobService.start("2020-01");
		assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

		scheduler.runRecapJob();

		assertThat(jdbcTemplate.queryForObject(
			"select count(*) from batch_job_execution", Integer.class)).isEqualTo(2);
		assertThat(jobExplorer.findRunningJobExecutions("recapJob")).hasSize(2);
	}

	@Test
	@DisplayName("실행 중인 달이 없으면 예약 실행이 작업을 시작하고(비동기), 끝나면 결과를 저장한다")
	void startsAndCompletesWhenNothingIsRunning() {
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt()))
			.thenReturn(new RunningRecordPage(List.of(GetRunningRecordAppResponseDto.builder()
				.id(UUID.randomUUID())
				.userId(UUID.randomUUID())
				.distance(5.0)
				.pace(5.0)
				.duration(Duration.ofMinutes(25))
				.createdAt(LocalDateTime.now())
				.build()), true));

		scheduler.runRecapJob();

		Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
			assertThat(jobExplorer.findJobInstancesByJobName("recapJob", 0, 10)).hasSize(1));
		Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
			assertThat(jobExplorer.findRunningJobExecutions("recapJob")).isEmpty());
		assertThat(jobExplorer.getLastJobExecution(jobExplorer.findJobInstancesByJobName("recapJob", 0, 1).get(0))
			.getStatus().name()).isEqualTo("COMPLETED");
	}

	/** 러닝 기록 호출이 처음 들어오면 entered를 열고, gate가 열릴 때까지 붙잡아 둔다 */
	private CountDownLatch givenBlockedRunningRecords() {
		CountDownLatch entered = new CountDownLatch(1);
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt())).thenAnswer(invocation -> {
			entered.countDown();
			if (!gate.await(30, TimeUnit.SECONDS)) {
				throw new IllegalStateException("테스트가 문을 열지 않았습니다");
			}
			return new RunningRecordPage(List.of(), true);
		});
		return entered;
	}
}
