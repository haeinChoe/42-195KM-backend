package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.infrastructure.job.scheduling.RecapJobScheduler;

/**
 * 발송이 시작된 달(DELIVERING, COMPLETED)은 다시 계산하지 못하는지 확인한다.
 * 사용자가 이미 받은 메일과 저장된 리캡이 달라지면 안 되기 때문이다. 막는 곳은 두 군데이다:
 * 작업을 시작하는 곳(API, 예약 실행)과, 작업 안에서 저장하는 트랜잭션(확인한 뒤 상태가 바뀌는 경쟁 상황 대비).
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapRerunGuardTest {

	private static final String JOBS = "/api/v1/app/userRecaps/jobs";
	private static final String MONTH = "2025-03";
	private static final int USERS = 20;

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private RecapJobService recapJobService;

	@Autowired
	private RecapJobScheduler scheduler;

	@Autowired
	private JobExplorer jobExplorer;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	@BeforeEach
	void clean() {
		jdbcTemplate.update("delete from p_recap_link");
		jdbcTemplate.update("delete from p_recap_delivery_outbox");
		jdbcTemplate.update("delete from p_recap_publication");
		jdbcTemplate.update("delete from p_recap");
	}

	@AfterEach
	void awaitRunningJobs() {
		Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
			assertThat(jobExplorer.findRunningJobExecutions("recapJob")).isEmpty());
	}

	@ParameterizedTest(name = "{0}이면 시작 API가 409 RECAP_ALREADY_DELIVERED로 거절하고 작업을 만들지 않는다")
	@ValueSource(strings = {"DELIVERING", "COMPLETED"})
	@DisplayName("발송이 시작된 달은 작업 시작 API가 거절한다")
	void startApiRejectsDeliveredMonth(String status) throws Exception {
		givenCalculatedMonth();
		jdbcTemplate.update("update p_recap_publication set status = ?", status);
		Snapshot before = snapshot();
		int executionsBefore = executionCount();

		mockMvc.perform(startRequest(MONTH))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RECAP_ALREADY_DELIVERED"))
			.andExpect(jsonPath("$.message").value("해당 월은 이미 발송이 시작되어 다시 계산할 수 없습니다."))
			.andExpect(jsonPath("$.status").value(409))
			.andExpect(jsonPath("$.data").doesNotExist());

		// 작업 실행 기록이 만들어지지 않았고, 데이터도 그대로다
		assertThat(executionCount()).isEqualTo(executionsBefore);
		assertThat(snapshot()).isEqualTo(before);
	}

	@ParameterizedTest(name = "{0}이면 시작 API가 작업을 시작한다")
	@ValueSource(strings = {"CALCULATED", "FILES_READY"})
	@DisplayName("발송이 시작되지 않은 달(처음이거나 CALCULATED, FILES_READY)은 다시 계산할 수 있다")
	void startApiAcceptsMonthBeforeDelivery(String status) throws Exception {
		givenCalculatedMonth();
		jdbcTemplate.update("update p_recap_publication set status = ?", status);
		givenRunningRecords(users(11, 30));

		mockMvc.perform(startRequest(MONTH)).andExpect(status().isAccepted());
		awaitRunningJobs();

		assertThat(publicationStatus()).isEqualTo("CALCULATED");
		assertThat(jdbcTemplate.queryForObject("select count(*) from p_recap_delivery_outbox", Integer.class))
			.isEqualTo(20);
	}

	@ParameterizedTest(name = "{0}이면 예약 실행은 로그를 남기고 건너뛴다")
	@ValueSource(strings = {"DELIVERING", "COMPLETED"})
	@DisplayName("발송이 시작된 달은 자정 예약 실행이 작업을 만들지 않고 건너뛴다")
	void schedulerSkipsDeliveredMonth(String status, CapturedOutput output) throws Exception {
		String scheduledMonth = RecapJobScheduler.targetMonthOf(Clock.system(RecapTimeZone.SEOUL));
		givenCalculatedMonth(scheduledMonth);
		jdbcTemplate.update("update p_recap_publication set status = ?", status);
		Snapshot before = snapshot();
		int executionsBefore = executionCount();

		scheduler.runRecapJob();

		assertThat(executionCount()).isEqualTo(executionsBefore);
		assertThat(snapshot()).isEqualTo(before);
		assertThat(output.getAll())
			.contains("해당 월은 이미 발송이 시작되어 이번 예약 실행을 건너뜁니다: targetMonth=" + scheduledMonth)
			// 건너뛴 것이지 실패로 처리된 것이 아니다
			.doesNotContain("recapJob 실행 실패");
	}

	@Test
	@DisplayName("시작할 때는 통과했어도 저장 직전에 발송이 시작되면 저장 단계가 실패하고 이전 결과가 그대로 남는다")
	void saveStepFailsWhenDeliveryStartsAfterTheStartCheck() throws Exception {
		givenCalculatedMonth();
		Snapshot before = snapshot();
		// 러닝 기록을 읽는 도중(= 시작 확인을 통과한 뒤, 저장 단계 전)에 발송 쪽이 상태를 DELIVERING으로 바꾼다
		givenRunningRecords(users(11, 30), () ->
			jdbcTemplate.update("update p_recap_publication set status = 'DELIVERING'"));

		RecapJobExecutionInfo started = recapJobService.start(MONTH);
		RecapJobExecutionInfo finished = awaitFinished(started.jobExecutionId());

		assertThat(finished.status()).isEqualTo("FAILED");
		assertThat(finished.steps()).extracting(RecapJobExecutionInfo.StepInfo::stepName)
			.containsExactly("apiCallStep", "recapSaveStep");
		assertThat(finished.failureMessages()).anyMatch(m -> m.contains("RECAP_ALREADY_DELIVERED")
			|| m.contains("이미 발송이 시작되어"));
		// 상태 변경(발송 쪽이 한 일)을 뺀 나머지는 그대로다
		Snapshot after = snapshot();
		assertThat(after.recaps()).isEqualTo(before.recaps());
		assertThat(after.outbox()).isEqualTo(before.outbox());
		assertThat(after.publications()).hasSize(1);
		assertThat(after.publications().get(0).get("status")).isEqualTo("DELIVERING");
		assertThat(after.publications().get(0).get("recipient_count")).isEqualTo(USERS);
	}

	@Test
	@DisplayName("저장 단계는 발행 행을 잠근다: 발송 쪽이 그 행을 잠그고 있으면 기다렸다가, 풀린 뒤의 상태로 판단한다")
	void saveStepWaitsForPublicationRowLockAndSeesTheNewStatus() throws Exception {
		givenCalculatedMonth();
		Snapshot before = snapshot();
		givenRunningRecords(users(11, 30));
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		// 발송 쪽 트랜잭션처럼 행을 잠그고 있는 동안 계산 작업이 저장 단계에 들어가게 한다.
		// (작업은 이미 열려 있는 트랜잭션 안에서 시작할 수 없으므로, 잠그는 쪽을 다른 스레드의 트랜잭션으로 둔다)
		CompletableFuture<Void> delivery = CompletableFuture.runAsync(() ->
			new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				jdbcTemplate.queryForObject(
					"select status from p_recap_publication where target_month = ? for update", String.class, MONTH);
				locked.countDown();
				try {
					release.await();
				} catch (InterruptedException e) {
					throw new IllegalStateException(e);
				}
				jdbcTemplate.update("update p_recap_publication set status = 'DELIVERING' where target_month = ?", MONTH);
			}));
		assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
		// 시작 확인은 잠그지 않고 읽기만 하므로 아직 CALCULATED인 달은 통과한다
		long executionId = recapJobService.start(MONTH).jobExecutionId();

		// 저장 단계가 그 행의 잠금을 기다리는 상태(Lock 대기)가 될 때까지 기다린다. 잠그지 않으면 대기하지 않고 지나가
		// 이 확인이 시간 초과로 실패한다
		Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
			assertThat(jdbcTemplate.queryForObject(
				"select count(*) from pg_stat_activity where wait_event_type = 'Lock'", Integer.class))
				.as("저장 단계가 발행 행의 잠금을 기다려야 한다").isEqualTo(1));
		// 기다리는 동안 발송 쪽이 상태를 바꾸고 커밋하면, 저장 단계는 바뀐 상태를 보고 거절해야 한다
		release.countDown();
		delivery.get(10, TimeUnit.SECONDS);

		RecapJobExecutionInfo finished = awaitFinished(executionId);
		assertThat(finished.status()).isEqualTo("FAILED");
		Snapshot after = snapshot();
		assertThat(after.recaps()).isEqualTo(before.recaps());
		assertThat(after.outbox()).isEqualTo(before.outbox());
		assertThat(after.publications().get(0).get("status")).isEqualTo("DELIVERING");
	}

	/** 사용자 1~20의 리캡을 한 번 계산해 둔다: 리캡, CALCULATED 발행, outbox 20행 */
	private void givenCalculatedMonth() throws Exception {
		givenCalculatedMonth(MONTH);
	}

	private void givenCalculatedMonth(String month) throws Exception {
		givenRunningRecords(users(1, USERS));
		RecapJobExecutionInfo started = recapJobService.start(month);
		RecapJobExecutionInfo finished = awaitFinished(started.jobExecutionId());
		assertThat(finished.status()).isEqualTo("COMPLETED");
		assertThat(publicationStatus()).isEqualTo("CALCULATED");
		assertThat(jdbcTemplate.queryForObject("select count(*) from p_recap_delivery_outbox", Integer.class))
			.isEqualTo(USERS);
	}

	private List<UUID> users(int fromInclusive, int toInclusive) {
		return IntStream.rangeClosed(fromInclusive, toInclusive).mapToObj(i -> new UUID(0, i)).toList();
	}

	private void givenRunningRecords(List<UUID> users) {
		givenRunningRecords(users, () -> {
		});
	}

	/** 러닝 기록 호출마다 beforeReturn을 실행한 뒤, 사용자마다 기록 1건을 돌려준다 */
	private void givenRunningRecords(List<UUID> users, Runnable beforeReturn) {
		List<GetRunningRecordAppResponseDto> records = new ArrayList<>();
		for (int i = 0; i < users.size(); i++) {
			records.add(GetRunningRecordAppResponseDto.builder()
				.id(UUID.randomUUID())
				.userId(users.get(i))
				.distance(3 + i * 0.5)
				.pace(4.0 + i * 0.25)
				.duration(Duration.ofMinutes(30))
				.createdAt(LocalDateTime.parse("2025-03-01T07:00").plusSeconds(i))
				.build());
		}
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt())).thenAnswer(invocation -> {
			beforeReturn.run();
			return new RunningRecordPage(records, true);
		});
	}

	private RecapJobExecutionInfo awaitFinished(long executionId) {
		Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100)).untilAsserted(() ->
			assertThat(recapJobService.get(executionId).status()).isIn("COMPLETED", "FAILED"));
		return recapJobService.get(executionId);
	}

	private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder startRequest(String month) {
		return post(JOBS).header("X-User-Role", "MASTER")
			.contentType(MediaType.APPLICATION_JSON).content("{\"targetMonth\":\"" + month + "\"}");
	}

	private int executionCount() {
		return jdbcTemplate.queryForObject("select count(*) from batch_job_execution", Integer.class);
	}

	private String publicationStatus() {
		return jdbcTemplate.queryForObject("select status from p_recap_publication", String.class);
	}

	private Snapshot snapshot() {
		return new Snapshot(
			jdbcTemplate.queryForList("select user_id, name, statistics, average_statistics, user_percentile "
				+ "from p_recap order by user_id, name"),
			jdbcTemplate.queryForList("select * from p_recap_publication order by id"),
			jdbcTemplate.queryForList("select * from p_recap_delivery_outbox order by id"));
	}

	private record Snapshot(List<Map<String, Object>> recaps, List<Map<String, Object>> publications,
							List<Map<String, Object>> outbox) {
	}
}
