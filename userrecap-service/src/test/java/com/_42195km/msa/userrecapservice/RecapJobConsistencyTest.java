package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntConsumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

import feign.FeignException;
import feign.Request;
import feign.Response;

/** 배치가 도는 동안 데이터가 바뀌거나 무언가 실패해도 결과가 맞는지 확인한다. */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@SpringBatchTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RecapJobConsistencyTest {

	private static final String DISTANCE = "누적 거리";
	private static final String PACE = "평균 페이스";

	@Autowired
	private JobLauncherTestUtils jobLauncherTestUtils;

	/** 잡이 둘(recapJob, recapFileJob)이라 JobLauncherTestUtils가 어느 잡을 돌릴지 스스로 정하지 못한다. 계산 잡을 지정한다 */
	@Autowired
	void selectRecapJob(JobLauncherTestUtils utils, @Qualifier("recapJob") Job recapJob) {
		utils.setJob(recapJob);
	}

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	private final UUID user = UUID.randomUUID();
	/** 러닝 기록 서비스의 테이블 역할. 테스트 도중에 바꿀 수 있다 */
	private final List<GetRunningRecordAppResponseDto> table = new ArrayList<>();
	private int apiCalls;

	@Test
	@DisplayName("읽는 도중에 이미 읽은 기록이 삭제돼도, 남은 기록을 빠뜨리지 않는다")
	void doesNotSkipWhenRecordIsDeletedWhileReading() throws Exception {
		GetRunningRecordAppResponseDto first = record(1.0, 5.0, "2025-03-01T07:00");
		table.addAll(List.of(first, record(2.0, 5.0, "2025-03-02T07:00"), record(4.0, 5.0, "2025-03-03T07:00")));
		givenApi(call -> {
			if (call == 2) {
				table.remove(first);
			}
		});

		runJob();

		// 1km는 삭제 전에 읽었고, 2km와 4km는 계속 남아 있었으므로 모두 합산돼야 한다
		assertThat(statistics(DISTANCE)).isEqualTo(7.0);
	}

	@Test
	@DisplayName("읽는 도중에 앞쪽 시각의 기록이 추가돼도, 같은 기록을 두 번 세지 않는다")
	void doesNotCountTwiceWhenRecordIsInsertedWhileReading() throws Exception {
		table.addAll(List.of(
			record(1.0, 5.0, "2025-03-01T07:00"),
			record(2.0, 5.0, "2025-03-02T07:00"),
			record(4.0, 5.0, "2025-03-03T07:00")));
		givenApi(call -> {
			if (call == 2) {
				table.add(record(8.0, 5.0, "2025-03-01T06:00"));
			}
		});

		runJob();

		// 이미 지나간 위치에 추가된 8km는 다음 실행에서 반영된다
		assertThat(statistics(DISTANCE)).isEqualTo(7.0);
	}

	@Test
	@DisplayName("API가 일시적으로 한 번 실패하면 다시 요청해서 끝까지 처리한다")
	void retriesTemporaryApiFailure() throws Exception {
		table.addAll(List.of(
			record(1.0, 5.0, "2025-03-01T07:00"),
			record(2.0, 5.0, "2025-03-02T07:00"),
			record(4.0, 5.0, "2025-03-03T07:00")));
		givenApi(call -> {
			if (call == 2) {
				throw serviceUnavailable();
			}
		});

		JobExecution execution = runJob();

		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(statistics(DISTANCE)).isEqualTo(7.0);
	}

	@Test
	@DisplayName("통계 저장 중 하나가 실패하면, 모든 통계가 이전 결과 그대로 남는다")
	void keepsPreviousResultWhenAnySaveFails() throws Exception {
		givenApi(call -> {
		});
		table.add(record(5.0, 5.0, "2025-03-01T07:00"));
		runJob();

		// 평균 페이스 저장만 실패하도록 DB에 제약을 건다
		jdbcTemplate.execute(
			"alter table p_recap add constraint fail_pace check (name <> '평균 페이스' or statistics < 100)");
		table.clear();
		table.add(record(9.0, 500.0, "2025-03-01T07:00"));

		JobExecution execution = runJob();

		assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(statistics(DISTANCE)).isEqualTo(5.0);
		assertThat(statistics(PACE)).isEqualTo(5.0);
	}

	/** 러닝 기록 API 대역. 한 번에 1건씩 주고, 요청마다 beforeCall(몇 번째 요청인지)을 먼저 실행한다 */
	private void givenApi(IntConsumer beforeCall) {
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt())).thenAnswer(invocation -> {
			beforeCall.accept(++apiCalls);
			LocalDateTime lastCreatedAt = invocation.getArgument(2);
			UUID lastId = invocation.getArgument(3);
			List<GetRunningRecordAppResponseDto> remaining = table.stream()
				.sorted(Comparator.comparing(GetRunningRecordAppResponseDto::createdAt)
					.thenComparing(GetRunningRecordAppResponseDto::id))
				.filter(r -> lastCreatedAt == null
					|| r.createdAt().isAfter(lastCreatedAt)
					|| (r.createdAt().isEqual(lastCreatedAt) && r.id().compareTo(lastId) > 0))
				.toList();
			return new RunningRecordPage(remaining.stream().limit(1).toList(), remaining.size() <= 1);
		});
	}

	private static FeignException serviceUnavailable() {
		Request request = Request.create(Request.HttpMethod.GET, "/api/v1/app/running-records",
			Map.of(), null, null, null);
		return FeignException.errorStatus("findRunningRecords",
			Response.builder().status(503).request(request).headers(Map.of()).build());
	}

	private GetRunningRecordAppResponseDto record(double distance, double pace, String createdAt) {
		return GetRunningRecordAppResponseDto.builder()
			.id(UUID.randomUUID())
			.userId(user)
			.distance(distance)
			.pace(pace)
			.duration(Duration.ofMinutes(30))
			.createdAt(LocalDateTime.parse(createdAt))
			.build();
	}

	private JobExecution runJob() throws Exception {
		return jobLauncherTestUtils.launchJob(new JobParametersBuilder()
			.addString("targetMonth", "2025-03")
			.addLong("time", System.nanoTime())
			.toJobParameters());
	}

	private Double statistics(String name) {
		return jdbcTemplate.queryForObject(
			"select statistics from p_recap where user_id = ? and name = ?", Double.class, user, name);
	}
}
