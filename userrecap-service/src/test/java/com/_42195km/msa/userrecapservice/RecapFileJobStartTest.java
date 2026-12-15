package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationRepository;
import com._42195km.msa.userrecapservice.infrastructure.file.RecapFileProperties;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapFilePrepareTasklet;
import com.jayway.jsonpath.JsonPath;

/**
 * 리캡 파일 작업을 시작하는 쪽을 확인한다: 시작할 수 있는 상태(CALCULATED, FILES_READY)와 없는 상태(발행 없음, DELIVERING,
 * COMPLETED), 같은 달 중복 실행 거절, MASTER 전용 API(202 + Location), 상태 조회 API에 이 작업이 나오는지.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, FlociS3Config.class})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapFileJobStartTest {

	private static final String MONTH = "2026-11";
	private static final String FILE_JOBS = "/api/v1/app/userRecaps/jobs/files";

	@Autowired
	private RecapJobService recapJobService;

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private JobRepository jobRepository;

	@Autowired
	private JobExplorer jobExplorer;

	@Autowired
	private JobLauncher jobLauncher;

	@Autowired
	@Qualifier("recapFileJob")
	private Job recapFileJob;

	@Autowired
	private RecapFileProperties fileProperties;

	@MockitoSpyBean
	private RecapFileStorage storage;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	private RecapFileFixture fixture;

	@BeforeEach
	void clean() {
		fixture = new RecapFileFixture(jdbcTemplate);
		fixture.clearAll();
		FlociS3Config.clearBucket();
		reset(storage);
	}

	@Test
	@DisplayName("계산된 적 없는 달은 409 RECAP_NOT_CALCULATED이고 작업이 만들어지지 않는다")
	void rejectsMonthWithoutPublication() {
		assertRejected(MONTH, UserRecapServiceCode.RECAP_NOT_CALCULATED);
	}

	@Test
	@DisplayName("발송이 시작된 달(DELIVERING, COMPLETED)은 409 RECAP_DELIVERY_ALREADY_STARTED이고 파일은 하나도 올라가지 않는다")
	void rejectsMonthWhoseDeliveryStarted() {
		fixture.calculated(MONTH, 5, "DELIVERING");
		fixture.calculated("2026-10", 5, "COMPLETED");

		assertRejected(MONTH, UserRecapServiceCode.RECAP_DELIVERY_ALREADY_STARTED);
		assertRejected("2026-10", UserRecapServiceCode.RECAP_DELIVERY_ALREADY_STARTED);

		verify(storage, never()).put(anyString(), anyString());
		assertThat(FlociS3Config.listKeys("recaps/")).isEmpty();
	}

	@Test
	@DisplayName("월 형식이 틀리면 400 RECAP_INVALID_TARGET_MONTH이다")
	void rejectsInvalidMonth() {
		for (String month : new String[] {null, "", "2026-13", "2026-1", "2026-11-01"}) {
			assertThatThrownBy(() -> recapJobService.startFileJob(month))
				.isInstanceOfSatisfying(CustomBusinessException.class,
					e -> assertThat(e.getCode()).isEqualTo(UserRecapServiceCode.INVALID_TARGET_MONTH));
		}
	}

	@Test
	@DisplayName("같은 달의 파일 작업이 이미 실행 중이면 409 RECAP_FILE_JOB_ALREADY_RUNNING이고, 다른 달은 시작되며, 끝나면 다시 시작할 수 있다")
	void rejectsSameMonthWhileFileJobRunning() throws Exception {
		fixture.calculated(MONTH, 3, "CALCULATED");
		fixture.calculated("2026-10", 3, "CALCULATED");
		// 스레드 풀 대기열에 있는 것과 같은 STARTING 실행 기록
		JobExecution running = jobRepository.createJobExecution("recapFileJob", parameters(MONTH));
		try {
			assertRejected(MONTH, UserRecapServiceCode.RECAP_FILE_JOB_ALREADY_RUNNING);

			RecapJobExecutionInfo other = recapJobService.startFileJob("2026-10");
			awaitFinished(other.jobExecutionId());
		} finally {
			finish(running, BatchStatus.FAILED);
		}

		RecapJobExecutionInfo again = recapJobService.startFileJob(MONTH);
		assertThat(awaitFinished(again.jobExecutionId()).status()).isEqualTo("COMPLETED");
	}

	@Test
	@DisplayName("같은 달의 계산 작업(recapJob)이 실행 중이면 409 RECAP_JOB_ALREADY_RUNNING이다 (재계산이 outbox를 바꾸는 중에 파일을 만들지 않는다)")
	void rejectsWhileCalculationRunning() throws Exception {
		fixture.calculated(MONTH, 3, "CALCULATED");
		JobExecution calculating = jobRepository.createJobExecution("recapJob", parameters(MONTH));
		try {
			assertRejected(MONTH, UserRecapServiceCode.RECAP_JOB_ALREADY_RUNNING);
		} finally {
			finish(calculating, BatchStatus.FAILED);
		}
	}

	@Test
	@DisplayName("FILES_READY인 달을 다시 돌려도 되고, 이미 올라간 파일은 올리지 않으며(업로드 0건) 발행은 FILES_READY로 남는다")
	void rerunOfFilesReadyUploadsNothing() throws Exception {
		long publicationId = fixture.calculated(MONTH, 6, "CALCULATED");
		assertThat(awaitFinished(recapJobService.startFileJob(MONTH).jobExecutionId()).status()).isEqualTo("COMPLETED");
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(6);
		reset(storage);

		RecapJobExecutionInfo rerun = awaitFinished(recapJobService.startFileJob(MONTH).jobExecutionId());

		assertThat(rerun.status()).isEqualTo("COMPLETED");
		verify(storage, never()).put(anyString(), anyString());
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");
		assertThat(fixture.pendingCount(publicationId)).isZero();
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(6);
	}

	@Test
	@DisplayName("시작을 기다리는 사이 발송이 시작되면 작업의 첫 단계가 거절해 FAILED가 되고, 파일은 올라가지 않는다")
	void firstStepRejectsWhenDeliveryStartedAfterLaunch() throws Exception {
		fixture.calculated(MONTH, 4, "DELIVERING");

		// launcher의 사전 확인을 거치지 않고 잡을 직접 돌린다(사전 확인과 실행 사이에 상태가 바뀐 경우)
		JobExecution execution = jobLauncher.run(recapFileJob, parameters(MONTH));

		assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
		assertThat(execution.getStepExecutions()).extracting(StepExecution::getStepName)
			.containsExactly("recapFilePrepareStep");
		assertThat(execution.getStepExecutions().iterator().next().getExitStatus().getExitDescription())
			.contains("발송이 시작되어 리캡 파일을 다시 만들 수 없습니다");
		verify(storage, never()).put(anyString(), anyString());
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("DELIVERING");
	}

	@Test
	@DisplayName("버킷이 설정되지 않았으면 첫 단계가 이유를 밝히고 멈춘다 (서버 기동은 막지 않는다)")
	void prepareStepFailsClearlyWithoutBucket() throws Exception {
		RecapFileProperties noBucket = new RecapFileProperties(
			new RecapFileProperties.S3("", "ap-northeast-2", "", false, "", "", 5), 4, 100,
			Duration.ofMinutes(5), Duration.ofDays(30));
		RecapFilePrepareTasklet tasklet = new RecapFilePrepareTasklet(mock(RecapPublicationRepository.class), noBucket);
		StepExecution stepExecution = new StepExecution("recapFilePrepareStep",
			new JobExecution(1L, parameters(MONTH)));

		assertThatThrownBy(() -> tasklet.execute(new StepContribution(stepExecution), null))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("RECAP_FILE_BUCKET");
	}

	@Test
	@DisplayName("API: MASTER가 아니면 403, 역할 헤더가 없으면 401, 월 형식이 틀리면 400, 계산 안 된 달은 409 envelope이다")
	void apiGuards() throws Exception {
		mockMvc.perform(startRequest(MONTH, "NORMAL")).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("E_DIFFERNT_PERMISSION"));
		mockMvc.perform(post(FILE_JOBS).contentType(MediaType.APPLICATION_JSON)
				.content("{\"targetMonth\":\"" + MONTH + "\"}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("E_ACCESS_DENIED"));
		mockMvc.perform(post(FILE_JOBS).header("X-User-Role", "MASTER").contentType(MediaType.APPLICATION_JSON)
				.content("{\"targetMonth\":\"2026-13\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RECAP_INVALID_TARGET_MONTH"));
		mockMvc.perform(startRequest(MONTH, "MASTER")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RECAP_NOT_CALCULATED"))
			.andExpect(jsonPath("$.status").value(409))
			.andExpect(jsonPath("$.message").value("해당 월의 리캡이 아직 계산되지 않았습니다."));

		fixture.calculated(MONTH, 2, "COMPLETED");
		mockMvc.perform(startRequest(MONTH, "MASTER")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RECAP_DELIVERY_ALREADY_STARTED"));
	}

	@Test
	@DisplayName("API: 202와 Location으로 답하고, 기존 상태 조회 API가 이 작업의 step(파티션 포함)과 합계(두 번 세지 않음)를 보여 준다")
	void apiStartsAndStatusEndpointShowsFileJob() throws Exception {
		int users = 130;
		fixture.calculated(MONTH, users, "CALCULATED");

		MvcResult accepted = mockMvc.perform(startRequest(MONTH, "MASTER"))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.code").value("RECAP_FILE_JOB_ACCEPTED"))
			.andExpect(jsonPath("$.status").value(202))
			.andExpect(jsonPath("$.data.jobName").value("recapFileJob"))
			.andExpect(jsonPath("$.data.targetMonth").value(MONTH))
			.andReturn();
		long id = ((Number)JsonPath.read(accepted.getResponse().getContentAsString(), "$.data.jobExecutionId"))
			.longValue();
		assertThat(accepted.getResponse().getHeader("Location")).isEqualTo("/api/v1/app/userRecaps/jobs/" + id);
		awaitFinished(id);

		String body = mockMvc.perform(get("/api/v1/app/userRecaps/jobs/{id}", id).header("X-User-Role", "MASTER"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.jobName").value("recapFileJob"))
			.andExpect(jsonPath("$.data.status").value("COMPLETED"))
			.andExpect(jsonPath("$.data.steps[0].stepName").value("recapFilePrepareStep"))
			.andExpect(jsonPath("$.data.steps[?(@.stepName=='recapFileUploadStep')].writeCount").value(users))
			.andExpect(jsonPath("$.data.steps[?(@.stepName=='recapFileCompleteStep')].status").value("COMPLETED"))
			// 워커 step은 매니저 step이 이미 합산했으므로 작업 합계는 사용자 수와 같다(두 배가 아니다)
			.andExpect(jsonPath("$.data.readCount").value(users))
			.andExpect(jsonPath("$.data.writeCount").value(users))
			.andReturn().getResponse().getContentAsString();
		// 파티션 워커 step(설정된 gridSize개)도 목록에 나온다
		List<String> stepNames = JsonPath.read(body, "$.data.steps[*].stepName");
		assertThat(stepNames.stream().filter(n -> n.startsWith("recapFileWorkerStep:partition")))
			.hasSize(fileProperties.gridSize());
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(users);
	}

	private void assertRejected(String month, UserRecapServiceCode code) {
		long before = jobExplorer.findJobInstancesByJobName("recapFileJob", 0, 100).size();
		assertThatThrownBy(() -> recapJobService.startFileJob(month))
			.isInstanceOfSatisfying(CustomBusinessException.class, e -> assertThat(e.getCode()).isEqualTo(code));
		assertThat(jobExplorer.findJobInstancesByJobName("recapFileJob", 0, 100)).hasSize((int)before);
	}

	private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder startRequest(String month,
		String role) {
		return post(FILE_JOBS).header("X-User-Role", role).contentType(MediaType.APPLICATION_JSON)
			.content("{\"targetMonth\":\"" + month + "\"}");
	}

	private RecapJobExecutionInfo awaitFinished(long jobExecutionId) {
		Awaitility.await().atMost(Duration.ofSeconds(60)).until(() ->
			!jobExplorer.getJobExecution(jobExecutionId).getStatus().isRunning());
		return recapJobService.get(jobExecutionId);
	}

	private void finish(JobExecution execution, BatchStatus status) {
		execution.setStatus(status);
		execution.setEndTime(LocalDateTime.now());
		jobRepository.update(execution);
	}

	private JobParameters parameters(String month) {
		return new JobParametersBuilder()
			.addString("targetMonth", month)
			.addLong("time", System.nanoTime())
			.toJobParameters();
	}
}
