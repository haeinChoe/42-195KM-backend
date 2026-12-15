package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.beans.factory.annotation.Autowired;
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

import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.application.service.client.UserEmailClient;
import com._42195km.msa.userrecapservice.domain.model.RecapFileKey;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;
import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender;
import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender.RecapMailMessage;
import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender.RecapMailSendException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;

/**
 * 메일 발송 배치(recapDeliveryJob)를 PostgreSQL + Floci(S3/SES) 위에서 검증한다.
 */
@SpringBootTest(properties = {
	"recap.delivery.grid-size=2",
	"recap.delivery.chunk-size=2"
})
@Import({PostgresContainerConfig.class, FlociS3Config.class})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapDeliveryJobTest {

	private static final String MONTH = "2026-11";
	private static final String DELIVERY_JOBS = "/api/v1/app/userRecaps/jobs/deliveries";
	private static final Pattern LINK_TOKEN_PATTERN = Pattern.compile(
		Pattern.quote(FlociS3Config.PUBLIC_BASE_URL + "/api/v1/userRecaps/links/") + "([A-Za-z0-9_-]{43})");
	private static final HttpClient HTTP = HttpClient.newHttpClient();
	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private JobExplorer jobExplorer;

	@Autowired
	private RecapJobService recapJobService;

	@Autowired
	private RecapFileStorage fileStorage;

	@Autowired
	private DataSource dataSource;

	@MockitoBean
	private UserEmailClient userEmailClient;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	@MockitoSpyBean
	private RecapMailSender mailSender;

	private RecapFileFixture fixture;

	@BeforeEach
	void clean() {
		fixture = new RecapFileFixture(jdbcTemplate);
		fixture.clearAll();
		FlociS3Config.clearBucket();
		reset(userEmailClient, mailSender);
	}

	@Test
	@DisplayName("E2E: 발송 배치 실행 -> Floci SES 발송 -> 메일 속 고정 링크 -> 302 presigned URL -> S3 HTML 200")
	void endToEndDeliveryThroughFlociSesAndPresignedRedirect() throws Exception {
		long pubId = fixture.calculated(MONTH, 5, "FILES_READY");
		Map<UUID, String> emails = new HashMap<>();
		for (int i = 1; i <= 4; i++) {
			UUID uid = RecapFileFixture.user(i);
			emails.put(uid, "e2e-runner" + i + "@example.com");
			fileStorage.put(RecapFileKey.of(MONTH, uid),
				"<!doctype html><html><body><h1>user-" + i + "</h1></body></html>");
		}
		// 5번 사용자는 이메일 없음 -> SKIPPED
		when(userEmailClient.findEmailsByUserIds(anyCollection())).thenAnswer(inv -> {
			@SuppressWarnings("unchecked")
			Collection<UUID> ids = (Collection<UUID>)inv.getArgument(0);
			Map<UUID, String> found = new HashMap<>();
			for (UUID id : ids) {
				if (emails.containsKey(id)) {
					found.put(id, emails.get(id));
				}
			}
			return found;
		});

		MvcResult accepted = mockMvc.perform(startRequest(MONTH, false, "MASTER"))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.code").value("RECAP_DELIVERY_JOB_ACCEPTED"))
			.andExpect(jsonPath("$.data.jobName").value("recapDeliveryJob"))
			.andReturn();
		long jobId = ((Number)JsonPath.read(accepted.getResponse().getContentAsString(), "$.data.jobExecutionId"))
			.longValue();
		assertThat(accepted.getResponse().getHeader("Location")).isEqualTo("/api/v1/app/userRecaps/jobs/" + jobId);

		RecapJobExecutionInfo info = awaitFinished(jobId);
		assertThat(info.status()).isEqualTo("COMPLETED");
		assertThat(info.readCount()).isEqualTo(5);
		assertThat(info.writeCount()).isEqualTo(4);
		assertThat(info.skipCount()).isZero();
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("COMPLETED");

		Integer sentRows = jdbcTemplate.queryForObject(
			"select count(*) from p_recap_delivery_outbox where publication_id = ? and status = 'SENT' "
				+ "and provider_message_id is not null and sent_at is not null",
			Integer.class, pubId);
		Integer skippedRows = jdbcTemplate.queryForObject(
			"select count(*) from p_recap_delivery_outbox where publication_id = ? and status = 'SKIPPED'",
			Integer.class, pubId);
		assertThat(sentRows).isEqualTo(4);
		assertThat(skippedRows).isEqualTo(1);

		// Floci SES에서 4명에게 보낸 메일을 모두 찾아 링크 -> 302 -> S3 원본 HTML 검증
		List<Map<String, Object>> sesMessages = FlociS3Config.sentEmails();
		for (int i = 1; i <= 4; i++) {
			String recipient = "e2e-runner" + i + "@example.com";
			String bodyText = findEmailContentForRecipient(sesMessages, recipient);
			assertThat(bodyText).isNotNull();
			Matcher matcher = LINK_TOKEN_PATTERN.matcher(bodyText);
			assertThat(matcher.find()).as("메일 본문에 열람 링크가 있어야 합니다: %s", recipient).isTrue();
			String token = matcher.group(1);

			MvcResult linkResult = mockMvc.perform(get("/api/v1/userRecaps/links/{token}", token))
				.andExpect(status().isFound())
				.andReturn();
			String location = linkResult.getResponse().getHeader("Location");
			HttpResponse<String> htmlResp = HTTP.send(
				HttpRequest.newBuilder(URI.create(location)).GET().build(),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			assertThat(htmlResp.statusCode()).isEqualTo(200);
			assertThat(htmlResp.body()).contains("user-" + i);
		}
	}

	@Test
	@DisplayName("재시도·부분 실패(DELIVERING 유지 + 잡 FAILED)·retryFailed=true 복구까지 정확히 동작한다")
	void retriesTransientFailureKeepsDeliveringOnPartialFailureAndRecoversWithRetryFailed() {
		long pubId = fixture.calculated(MONTH, 3, "FILES_READY");
		UUID u1 = RecapFileFixture.user(1); // 일시 오류 2회 후 성공
		UUID u2 = RecapFileFixture.user(2); // 영구 오류 -> FAILED -> 나중 retryFailed=true 시 성공
		UUID u3 = RecapFileFixture.user(3); // 정상 성공
		Map<UUID, String> emails = Map.of(
			u1, "retry-1@example.com",
			u2, "perm-2@example.com",
			u3, "ok-3@example.com"
		);
		when(userEmailClient.findEmailsByUserIds(anyCollection())).thenReturn(emails);

		AtomicInteger u1Attempts = new AtomicInteger();
		AtomicInteger u2ShouldFail = new AtomicInteger(1);
		doAnswer(inv -> {
			RecapMailMessage msg = inv.getArgument(0);
			if ("retry-1@example.com".equals(msg.toEmail()) && u1Attempts.incrementAndGet() <= 2) {
				throw new RecapMailSendException("429 Throttling", null, true);
			}
			if ("perm-2@example.com".equals(msg.toEmail()) && u2ShouldFail.get() == 1) {
				throw new RecapMailSendException("400 MessageRejected", null, false);
			}
			return inv.callRealMethod();
		}).when(mailSender).send(any());

		RecapJobExecutionInfo firstRun = awaitFinished(recapJobService.startDeliveryJob(MONTH, false).jobExecutionId());
		assertThat(firstRun.status()).isEqualTo("FAILED");
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("DELIVERING");
		assertThat(firstRun.skipCount()).isEqualTo(1);
		assertThat(statusOf(pubId, u1)).isEqualTo("SENT");
		assertThat(attemptsOf(pubId, u1)).isEqualTo(3);
		assertThat(statusOf(pubId, u2)).isEqualTo("FAILED");
		assertThat(attemptsOf(pubId, u2)).isEqualTo(1);
		assertThat(statusOf(pubId, u3)).isEqualTo("SENT");

		// retryFailed=false로 다시 돌려도 FAILED 행은 건드리지 않는다
		RecapJobExecutionInfo skippedFailed = awaitFinished(
			recapJobService.startDeliveryJob(MONTH, false).jobExecutionId());
		assertThat(skippedFailed.status()).isEqualTo("FAILED");
		assertThat(statusOf(pubId, u2)).isEqualTo("FAILED");
		assertThat(attemptsOf(pubId, u2)).isEqualTo(1);

		// 오류 해소 후 retryFailed=true 실행: u2만 1회 더 시도해 성공, u1/u3 중복 발송 없음, 발행 COMPLETED
		u2ShouldFail.set(0);
		RecapJobExecutionInfo recovered = awaitFinished(
			recapJobService.startDeliveryJob(MONTH, true).jobExecutionId());
		assertThat(recovered.status()).isEqualTo("COMPLETED");
		assertThat(recovered.readCount()).isEqualTo(1);
		assertThat(recovered.writeCount()).isEqualTo(1);
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("COMPLETED");
		assertThat(statusOf(pubId, u2)).isEqualTo("SENT");
		assertThat(attemptsOf(pubId, u2)).isEqualTo(2);

		// u2 outbox에 발급된 링크가 2개(1:N)인지 확인 (1차 발송 + 재시도 발송)
		Integer u2Links = jdbcTemplate.queryForObject(
			"select count(*) from p_recap_link where user_id = ? and target_month = ?", Integer.class, u2, MONTH);
		assertThat(u2Links).isEqualTo(2);
		// 총 send 호출: u1(3회) + u2(1차 1회 + 복구 1회) + u3(1회) = 6회
		verify(mailSender, times(6)).send(any());
	}

	@Test
	@DisplayName("권한·입력 오류·발행 상태 가드(409)를 올바른 code로 거절한다")
	void guardsDeliveryJobStart() throws Exception {
		mockMvc.perform(startRequest(MONTH, false, "NORMAL"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("E_DIFFERNT_PERMISSION"));

		mockMvc.perform(startRequest("2026-13", false, "MASTER"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RECAP_INVALID_TARGET_MONTH"));

		mockMvc.perform(startRequest(MONTH, false, "MASTER"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RECAP_NOT_CALCULATED"));

		fixture.calculated(MONTH, 1, "CALCULATED");
		mockMvc.perform(startRequest(MONTH, false, "MASTER"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RECAP_FILES_NOT_READY"));

		fixture.clearAll();
		fixture.calculated(MONTH, 1, "COMPLETED");
		mockMvc.perform(startRequest(MONTH, false, "MASTER"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RECAP_DELIVERY_ALREADY_COMPLETED"));
	}

	@Test
	@DisplayName("SES 메일을 보내는 동안에는 DB 커넥션을 점유하지 않는다 (activeConnections == 0)")
	void holdsZeroDbConnectionsWhileSendingMail() throws Exception {
		fixture.calculated(MONTH, 1, "FILES_READY");
		UUID u1 = RecapFileFixture.user(1);
		when(userEmailClient.findEmailsByUserIds(anyCollection())).thenReturn(Map.of(u1, "conn-test@example.com"));

		CountDownLatch sending = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		doAnswer(inv -> {
			sending.countDown();
			assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
			return "mock-msg-id";
		}).when(mailSender).send(any());

		long jobId = recapJobService.startDeliveryJob(MONTH, false).jobExecutionId();
		assertThat(sending.await(10, TimeUnit.SECONDS)).isTrue();
		HikariDataSource hikari = (HikariDataSource)dataSource;
		assertThat(hikari.getHikariPoolMXBean().getActiveConnections()).isZero();
		release.countDown();

		assertThat(awaitFinished(jobId).status()).isEqualTo("COMPLETED");
	}

	private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder startRequest(String month,
		boolean retryFailed, String role) {
		return post(DELIVERY_JOBS)
			.header("X-User-Role", role)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"targetMonth\":\"" + month + "\",\"retryFailed\":" + retryFailed + "}");
	}

	private RecapJobExecutionInfo awaitFinished(long jobExecutionId) {
		Awaitility.await().atMost(Duration.ofSeconds(60)).until(() ->
			!jobExplorer.getJobExecution(jobExecutionId).getStatus().isRunning());
		return recapJobService.get(jobExecutionId);
	}

	private String statusOf(long pubId, UUID userId) {
		return jdbcTemplate.queryForObject(
			"select status from p_recap_delivery_outbox where publication_id = ? and user_id = ?",
			String.class, pubId, userId);
	}

	private int attemptsOf(long pubId, UUID userId) {
		return jdbcTemplate.queryForObject(
			"select attempt_count from p_recap_delivery_outbox where publication_id = ? and user_id = ?",
			Integer.class, pubId, userId);
	}

	private static String findEmailContentForRecipient(List<Map<String, Object>> messages, String recipient)
		throws Exception {
		for (Map<String, Object> msg : messages) {
			String serialized = MAPPER.writeValueAsString(msg);
			if (serialized.contains(recipient)) {
				return serialized;
			}
		}
		return null;
	}
}
