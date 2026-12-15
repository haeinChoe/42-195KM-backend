package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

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
import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

/**
 * 월간 리캡 잡을 처음부터 끝까지 실행하고, DB에 저장된 결과를 확인한다.
 * 러닝 기록 API만 가짜(mock)로 바꾼다.
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@SpringBatchTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RecapJobTest {

	private static final String DISTANCE = "누적 거리";
	private static final String PACE = "평균 페이스";

	private final UUID userA = UUID.randomUUID();
	private final UUID userB = UUID.randomUUID();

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

	@Test
	@DisplayName("각 사용자에게 자신의 누적 거리를 저장한다")
	void savesEachUsersOwnDistance() throws Exception {
		givenRunningRecords(
			record(userA, 5.0, 5.0, "2025-03-01T07:00"),
			record(userA, 7.0, 5.0, "2025-03-02T07:00"),
			record(userB, 3.0, 5.0, "2025-03-01T07:00"));

		runJob("2025-03");

		assertThat(statistics(userA, DISTANCE)).isEqualTo(12.0);
		assertThat(statistics(userB, DISTANCE)).isEqualTo(3.0);
	}

	@Test
	@DisplayName("거리는 길수록 순위가 높다 (상위 0%가 1등)")
	void ranksLongerDistanceHigher() throws Exception {
		givenRunningRecords(
			record(userA, 10.0, 5.0, "2025-03-01T07:00"),
			record(userB, 3.0, 5.0, "2025-03-01T07:00"));

		runJob("2025-03");

		assertThat(percentile(userA, DISTANCE)).isEqualTo(0.0);
		assertThat(percentile(userB, DISTANCE)).isEqualTo(50.0);
	}

	@Test
	@DisplayName("페이스는 숫자가 작을수록(빠를수록) 순위가 높다")
	void ranksFasterPaceHigher() throws Exception {
		givenRunningRecords(
			record(userA, 5.0, 4.0, "2025-03-01T07:00"),
			record(userB, 5.0, 6.0, "2025-03-01T07:00"));

		runJob("2025-03");

		assertThat(percentile(userA, PACE)).isEqualTo(0.0);
		assertThat(percentile(userB, PACE)).isEqualTo(50.0);
	}

	@Test
	@DisplayName("말일 낮에 뛴 기록도 그 달에 포함한다")
	void includesRecordsOnLastDayOfMonth() throws Exception {
		givenRunningRecords(
			record(userA, 5.0, 5.0, "2025-03-01T07:00"),
			record(userA, 7.0, 5.0, "2025-03-31T18:00"));

		runJob("2025-03");

		assertThat(statistics(userA, DISTANCE)).isEqualTo(12.0);
	}

	@Test
	@DisplayName("서울 12월 1일 06:00 기록은 12월 리캡에 들어가고 11월에는 들어가지 않는다 (UTC로 자르면 11월로 묶인다)")
	void recordAtSeoulMorningOfFirstBelongsToThatMonth() throws Exception {
		// 2026-11-30T21:00Z == 2026-12-01T06:00 KST. 서버가 UTC였을 때 이 기록은 11월로 묶였다
		LocalDateTime firstMorning = LocalDateTime.ofInstant(Instant.parse("2026-11-30T21:00:00Z"), RecapTimeZone.SEOUL);
		assertThat(firstMorning).isEqualTo(LocalDateTime.parse("2026-12-01T06:00"));
		givenRunningRecords(
			record(userA, 4.0, 5.0, "2026-11-30T23:59"),
			record(userB, 3.0, 5.0, firstMorning.toString()));

		runJob("2026-11");
		// 11월에는 11월 30일 23:59의 기록만 있다
		assertThat(rowCount()).isEqualTo(2);
		assertThat(statistics(userA, DISTANCE)).isEqualTo(4.0);

		runJob("2026-12");
		// 12월 결과에는 12월 1일 06:00의 기록만 있다
		assertThat(statistics(userB, DISTANCE)).isEqualTo(3.0);
		assertThat(jdbcTemplate.queryForObject(
			"select count(*) from p_recap where target_month = '2026-12' and user_id = ?", Integer.class, userA)).isZero();
	}

	@Test
	@DisplayName("같은 달을 다시 실행해도 결과가 중복되거나 불어나지 않는다")
	void rerunDoesNotDuplicate() throws Exception {
		givenRunningRecords(
			record(userA, 5.0, 5.0, "2025-03-01T07:00"),
			record(userB, 3.0, 5.0, "2025-03-01T07:00"));

		runJob("2025-03");
		runJob("2025-03");

		// 사용자 2명 x 통계 2종
		assertThat(rowCount()).isEqualTo(4);
		assertThat(statistics(userA, DISTANCE)).isEqualTo(5.0);
	}

	@Test
	@DisplayName("그 달에 기록이 하나도 없어도 잡은 성공한다")
	void succeedsWithoutRecords() throws Exception {
		givenRunningRecords();

		runJob("2025-03");

		assertThat(rowCount()).isZero();
	}

	/**
	 * 러닝 기록 API 대역: 요청받은 기간의 기록만 돌려준다.
	 * 여러 페이지를 이어 읽는지도 확인하도록 한 페이지에 1건씩만 담는다.
	 */
	private void givenRunningRecords(GetRunningRecordAppResponseDto... records) {
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt())).thenAnswer(invocation -> {
			LocalDateTime start = invocation.getArgument(0);
			LocalDateTime end = invocation.getArgument(1);
			LocalDateTime lastCreatedAt = invocation.getArgument(2);
			UUID lastId = invocation.getArgument(3);
			List<GetRunningRecordAppResponseDto> remaining = Arrays.stream(records)
				.filter(r -> !r.createdAt().isBefore(start) && r.createdAt().isBefore(end))
				.sorted(Comparator.comparing(GetRunningRecordAppResponseDto::createdAt)
					.thenComparing(GetRunningRecordAppResponseDto::id))
				.filter(r -> lastCreatedAt == null
					|| r.createdAt().isAfter(lastCreatedAt)
					|| (r.createdAt().isEqual(lastCreatedAt) && r.id().compareTo(lastId) > 0))
				.toList();
			return new RunningRecordPage(remaining.stream().limit(1).toList(), remaining.size() <= 1);
		});
	}

	private GetRunningRecordAppResponseDto record(UUID userId, double distance, double pace, String createdAt) {
		return GetRunningRecordAppResponseDto.builder()
			.id(UUID.randomUUID())
			.userId(userId)
			.distance(distance)
			.pace(pace)
			.duration(Duration.ofMinutes((long)(distance * pace)))
			.createdAt(LocalDateTime.parse(createdAt))
			.build();
	}

	private void runJob(String targetMonth) throws Exception {
		JobExecution execution = jobLauncherTestUtils.launchJob(new JobParametersBuilder()
			.addString("targetMonth", targetMonth)
			.addLong("time", System.nanoTime())
			.toJobParameters());

		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
	}

	private Double statistics(UUID userId, String name) {
		return jdbcTemplate.queryForObject(
			"select statistics from p_recap where user_id = ? and name = ?", Double.class, userId, name);
	}

	private Double percentile(UUID userId, String name) {
		return jdbcTemplate.queryForObject(
			"select user_percentile from p_recap where user_id = ? and name = ?", Double.class, userId, name);
	}

	private int rowCount() {
		return jdbcTemplate.queryForObject("select count(*) from p_recap", Integer.class);
	}
}
