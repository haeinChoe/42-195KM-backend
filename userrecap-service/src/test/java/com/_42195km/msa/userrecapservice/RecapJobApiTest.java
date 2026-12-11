package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com.jayway.jsonpath.JsonPath;

/**
 * 리캡 작업 API(/api/v1/app/userRecaps/jobs)를 확인한다: MASTER 전용, 비동기 시작(202), 같은 월 중복 실행 409, 상태 조회.
 * 러닝 기록 API는 가짜(mock)로 바꾸고, 작업이 "실행 중"인 상태를 만들려고 그 호출을 문(latch)으로 잡아 둔다.
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapJobApiTest {

	private static final String JOBS = "/api/v1/app/userRecaps/jobs";

	private final UUID runner = UUID.randomUUID();
	/** 러닝 기록 호출을 여기서 잡아 둔다. 열기 전에는 작업이 apiCallStep에서 멈춰 있다 */
	private final CountDownLatch gate = new CountDownLatch(1);
	private final List<Long> startedExecutions = new ArrayList<>();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	@BeforeEach
	void clean() {
		jdbcTemplate.update("delete from p_recap");
	}

	/** 열린 채로 남은 작업이 다른 테스트의 스레드 풀을 막지 않게 문을 열고, 끝나기를 기다린다 */
	@AfterEach
	void releaseAndWait() {
		gate.countDown();
		startedExecutions.forEach(id -> awaitFinished(id));
	}

	@Test
	@DisplayName("MASTER가 아니면 작업을 시작하지 못한다 (403, 러닝 기록 서비스는 호출하지 않는다)")
	void nonMasterCannotStart() throws Exception {
		mockMvc.perform(startRequest("2025-03", "NORMAL"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("E_DIFFERNT_PERMISSION"))
			.andExpect(jsonPath("$.status").value(403));
		mockMvc.perform(startRequest("2025-03", "COMPANY"))
			.andExpect(status().isForbidden());
		verify(runningRecordClient, never()).findRunningRecords(any(), any(), any(), any(), anyInt());
	}

	@Test
	@DisplayName("역할 헤더가 없으면(게이트웨이를 우회한 호출) 401 E_ACCESS_DENIED envelope이다")
	void missingRoleHeaderIsUnauthorized() throws Exception {
		mockMvc.perform(post(JOBS).contentType(MediaType.APPLICATION_JSON).content("{\"targetMonth\":\"2025-03\"}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("E_ACCESS_DENIED"));
		mockMvc.perform(get(JOBS + "/1"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("E_ACCESS_DENIED"));
	}

	@Test
	@DisplayName("targetMonth가 없거나 yyyy-MM이 아니면 400 envelope이고 작업은 만들어지지 않는다")
	void invalidTargetMonthIsBadRequest() throws Exception {
		for (String body : new String[] {"{}", "{\"targetMonth\":null}", "{\"targetMonth\":\"2025-13\"}",
			"{\"targetMonth\":\"2025-3\"}", "{\"targetMonth\":\"\"}", "{\"targetMonth\":\"2025-03-01\"}"}) {
			mockMvc.perform(post(JOBS).header("X-User-Role", "MASTER")
					.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("RECAP_INVALID_TARGET_MONTH"))
				.andExpect(jsonPath("$.status").value(400));
		}
		verify(runningRecordClient, never()).findRunningRecords(any(), any(), any(), any(), anyInt());
	}

	@Test
	@DisplayName("작업이 끝나기를 기다리지 않고 202와 Location으로 답하고, 끝나면 step별 결과를 읽을 수 있다")
	void startsAsynchronouslyAndReportsProgress() throws Exception {
		CountDownLatch entered = givenBlockedRunningRecords(record(runner, 5.0, 4.0, "2025-04-02T07:00"),
			record(runner, 7.0, 6.0, "2025-04-03T07:00"));

		// 러닝 기록 호출이 문에 막혀 있는데도 요청이 돌아와야 한다(= 요청 스레드가 작업을 실행하지 않는다)
		MvcResult accepted = mockMvc.perform(startRequest("2025-04", "MASTER"))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.code").value("RECAP_JOB_ACCEPTED"))
			.andExpect(jsonPath("$.status").value(202))
			.andExpect(jsonPath("$.message").isNotEmpty())
			.andExpect(jsonPath("$.data.jobName").value("recapJob"))
			.andExpect(jsonPath("$.data.targetMonth").value("2025-04"))
			.andExpect(jsonPath("$.data.status").value(Matchers.not("COMPLETED")))
			.andReturn();
		long id = executionId(accepted);
		startedExecutions.add(id);
		assertThat(accepted.getResponse().getHeader("Location")).isEqualTo(JOBS + "/" + id);
		assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

		// 실행 중: 끝나는 시각이 없다. job의 exitCode는 끝나기 전까지 UNKNOWN이고, EXECUTING은 step에만 있다
		mockMvc.perform(getExecution(id, "MASTER"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.status").value("STARTED"))
			.andExpect(jsonPath("$.data.exitCode").value("UNKNOWN"))
			.andExpect(jsonPath("$.data.endTime").doesNotExist())
			.andExpect(jsonPath("$.data.steps[0].stepName").value("apiCallStep"))
			.andExpect(jsonPath("$.data.steps[0].exitCode").value("EXECUTING"))
			.andExpect(jsonPath("$.data.steps[0].endTime").doesNotExist());

		gate.countDown();
		awaitFinished(id);

		mockMvc.perform(getExecution(id, "MASTER"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("RECAP_JOB_GET_SUCCESS"))
			.andExpect(jsonPath("$.status").value(200))
			.andExpect(jsonPath("$.data.jobExecutionId").value(id))
			.andExpect(jsonPath("$.data.status").value("COMPLETED"))
			.andExpect(jsonPath("$.data.exitCode").value("COMPLETED"))
			.andExpect(jsonPath("$.data.endTime").isNotEmpty())
			.andExpect(jsonPath("$.data.failureMessages.length()").value(0))
			// step은 실행 순서대로다
			.andExpect(jsonPath("$.data.steps.length()").value(2))
			.andExpect(jsonPath("$.data.steps[0].stepName").value("apiCallStep"))
			.andExpect(jsonPath("$.data.steps[0].status").value("COMPLETED"))
			.andExpect(jsonPath("$.data.steps[0].readCount").value(2))
			.andExpect(jsonPath("$.data.steps[0].writeCount").value(2))
			.andExpect(jsonPath("$.data.steps[1].stepName").value("recapSaveStep"))
			.andExpect(jsonPath("$.data.steps[1].status").value("COMPLETED"))
			// recapSaveStep은 tasklet이라 read/write는 0이고 저장한 뒤 commit이 1이다
			.andExpect(jsonPath("$.data.steps[1].readCount").value(0))
			.andExpect(jsonPath("$.data.steps[1].writeCount").value(0))
			.andExpect(jsonPath("$.data.steps[1].commitCount").value(1))
			// job 수준의 합계는 step들의 합이다
			.andExpect(jsonPath("$.data.readCount").value(2))
			.andExpect(jsonPath("$.data.writeCount").value(2))
			.andExpect(jsonPath("$.data.skipCount").value(0));

		// 끝난 결과를 조회 API로 읽는다 (7 + 5 = 12, 평균 페이스 5.0)
		mockMvc.perform(get("/api/v1/userRecaps/{userId}", runner).param("targetMonth", "2025-04")
				.header("X-User-Id", runner).header("X-User-Role", "NORMAL"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.summaries[0].statistics").value(12.0))
			.andExpect(jsonPath("$.data.summaries[1].statistics").value(5.0));
	}

	@Test
	@DisplayName("같은 월의 작업이 실행 중이거나 대기 중이면 409이고, 다른 월은 시작되며, 끝나면 다시 시작할 수 있다")
	void rejectsSameMonthWhileRunning() throws Exception {
		CountDownLatch entered = givenBlockedRunningRecords();

		long first = start("2025-05");
		long other = start("2025-06");
		// 스레드 풀(2개)이 꽉 찼을 때 들어온 3번째 작업은 대기열에서 STARTING이다 (아직 start_time이 없다)
		long queued = start("2025-07");
		assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

		for (String month : new String[] {"2025-05", "2025-06", "2025-07"}) {
			mockMvc.perform(startRequest(month, "MASTER"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RECAP_JOB_ALREADY_RUNNING"))
				.andExpect(jsonPath("$.message").value("해당 월의 리캡 작업이 이미 실행 중입니다."))
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.data").doesNotExist());
		}
		mockMvc.perform(getExecution(queued, "MASTER"))
			.andExpect(jsonPath("$.data.status").value("STARTING"))
			.andExpect(jsonPath("$.data.startTime").doesNotExist());
		assertThat(first).isNotEqualTo(other);

		gate.countDown();
		awaitFinished(first);
		awaitFinished(other);
		awaitFinished(queued);

		// 끝난 달은 다시 시작할 수 있다 (재실행은 결과를 교체한다)
		long rerun = start("2025-05");
		awaitFinished(rerun);
	}

	@Test
	@DisplayName("없는 작업 실행은 404이고, 작업 상태 조회도 MASTER 전용이다")
	void unknownExecutionIsNotFound() throws Exception {
		mockMvc.perform(getExecution(999_999_999L, "MASTER"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("RECAP_JOB_EXECUTION_NOT_FOUND"))
			.andExpect(jsonPath("$.message").value("존재하지 않는 리캡 작업입니다."))
			.andExpect(jsonPath("$.status").value(404));
		mockMvc.perform(getExecution(1L, "NORMAL"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("E_DIFFERNT_PERMISSION"));
	}

	@Test
	@DisplayName("작업이 실패하면 FAILED와 실패 원인을 알려 주고, 같은 월을 다시 시작할 수 있다")
	void reportsFailure() throws Exception {
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt()))
			.thenThrow(new IllegalStateException("러닝 기록 서비스 장애"));

		long id = start("2025-08");
		awaitFinished(id);

		mockMvc.perform(getExecution(id, "MASTER"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.status").value("FAILED"))
			.andExpect(jsonPath("$.data.exitCode").value("FAILED"))
			.andExpect(jsonPath("$.data.exitDescription").value(Matchers.containsString("러닝 기록 서비스 장애")))
			.andExpect(jsonPath("$.data.failureMessages[0]").value(Matchers.containsString("러닝 기록 서비스 장애")))
			.andExpect(jsonPath("$.data.steps.length()").value(1))
			.andExpect(jsonPath("$.data.steps[0].status").value("FAILED"));

		// 실패한 작업은 "실행 중"이 아니므로 막지 않는다
		startedExecutions.add(startExpectingAccepted("2025-08"));
	}

	private long start(String month) throws Exception {
		long id = startExpectingAccepted(month);
		startedExecutions.add(id);
		return id;
	}

	private long startExpectingAccepted(String month) throws Exception {
		return executionId(mockMvc.perform(startRequest(month, "MASTER"))
			.andExpect(status().isAccepted())
			.andExpect(header().exists("Location"))
			.andReturn());
	}

	private long executionId(MvcResult result) throws Exception {
		return ((Number)JsonPath.read(result.getResponse().getContentAsString(), "$.data.jobExecutionId")).longValue();
	}

	private MockHttpServletRequestBuilder startRequest(String month,
		String role) {
		return post(JOBS).header("X-User-Role", role)
			.contentType(MediaType.APPLICATION_JSON).content("{\"targetMonth\":\"" + month + "\"}");
	}

	private MockHttpServletRequestBuilder getExecution(long id,
		String role) {
		return get(JOBS + "/" + id).header("X-User-Role", role);
	}

	/** 작업이 끝날 때까지(COMPLETED/FAILED) 상태 API를 폴링한다 */
	private void awaitFinished(long id) {
		Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
			String body = mockMvc.perform(getExecution(id, "MASTER")).andReturn().getResponse().getContentAsString();
			assertThat((String)JsonPath.read(body, "$.data.status")).isIn("COMPLETED", "FAILED");
		});
	}

	/**
	 * 러닝 기록 호출이 처음 들어오면 entered를 열고, gate가 열릴 때까지 붙잡아 둔다. 문이 열리면 records를 돌려준다.
	 * records를 주지 않으면 기록이 없는 달처럼 빈 페이지를 돌려준다.
	 */
	private CountDownLatch givenBlockedRunningRecords(GetRunningRecordAppResponseDto... records) {
		CountDownLatch entered = new CountDownLatch(1);
		List<GetRunningRecordAppResponseDto> content = List.of(records);
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt())).thenAnswer(invocation -> {
			entered.countDown();
			if (!gate.await(30, TimeUnit.SECONDS)) {
				throw new IllegalStateException("테스트가 문을 열지 않았습니다");
			}
			LocalDateTime start = invocation.getArgument(0);
			List<GetRunningRecordAppResponseDto> inMonth = content.stream()
				.filter(r -> !r.createdAt().isBefore(start) && r.createdAt().isBefore(invocation.getArgument(1)))
				.toList();
			return new RunningRecordPage(inMonth, true);
		});
		return entered;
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
}
