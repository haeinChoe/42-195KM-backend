package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com._42195km.msa.userrecapservice.application.service.RecapLinkService;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.domain.model.RecapDeliveryOutbox;
import com._42195km.msa.userrecapservice.domain.model.RecapFileKey;
import com._42195km.msa.userrecapservice.domain.model.RecapLinkToken;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;

import jakarta.persistence.EntityManager;

/**
 * 리캡 열람 링크 발급과 presigned URL 302 리다이렉트를 PostgreSQL + Floci S3 위에서 검증한다.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, FlociS3Config.class})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapLinkApiTest {

	private static final String MONTH = "2026-11";
	private static final HttpClient HTTP = HttpClient.newHttpClient();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private RecapLinkService recapLinkService;

	@Autowired
	private RecapFileStorage fileStorage;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	private RecapFileFixture fixture;

	@BeforeEach
	void clean() {
		fixture = new RecapFileFixture(jdbcTemplate);
		fixture.clearAll();
		FlociS3Config.clearBucket();
	}

	@Test
	@DisplayName("유효한 링크를 열면 인증 헤더 없이 302 + 5분 presigned URL로 넘기고, 그 주소에서 원본 HTML을 받는다")
	void redirectsToPresignedUrlAndServesHtmlFromFloci() throws Exception {
		long pubId = fixture.calculated(MONTH, 1, "FILES_READY");
		UUID userId = RecapFileFixture.user(1);
		long outboxId = outboxId(pubId, userId);
		String html = "<!doctype html><html lang=\"ko\"><body><h1>42.195KM 리캡</h1></body></html>";
		fileStorage.put(RecapFileKey.of(MONTH, userId), html);

		String rawToken = recapLinkService.issue(outboxRef(outboxId), MONTH);

		// DB에는 원문 토큰이 아니라 SHA-256 해시만 저장돼야 한다
		Integer byRaw = jdbcTemplate.queryForObject(
			"select count(*) from p_recap_link where token_hash = ?", Integer.class, rawToken);
		Integer byHash = jdbcTemplate.queryForObject(
			"select count(*) from p_recap_link where token_hash = ?", Integer.class, RecapLinkToken.sha256Hex(rawToken));
		assertThat(byRaw).isZero();
		assertThat(byHash).isEqualTo(1);

		MvcResult result = mockMvc.perform(get("/api/v1/userRecaps/links/{token}", rawToken))
			.andExpect(status().isFound())
			.andExpect(header().string("Cache-Control", "no-store"))
			.andExpect(header().string("Referrer-Policy", "no-referrer"))
			.andReturn();

		String location = result.getResponse().getHeader("Location");
		assertThat(location).contains("X-Amz-Expires=300");

		HttpResponse<String> s3Response = HTTP.send(
			HttpRequest.newBuilder(URI.create(location)).GET().build(),
			HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertThat(s3Response.statusCode()).isEqualTo(200);
		assertThat(s3Response.body()).isEqualTo(html);
	}

	@Test
	@DisplayName("다회 열람과 재발송 시 1:N 새 토큰 발급이 모두 동작한다")
	void allowsMultipleOpensAndMultipleTokensPerOutbox() throws Exception {
		long pubId = fixture.calculated(MONTH, 1, "FILES_READY");
		UUID userId = RecapFileFixture.user(1);
		long outboxId = outboxId(pubId, userId);
		fileStorage.put(RecapFileKey.of(MONTH, userId), "<html>ok</html>");

		String firstToken = recapLinkService.issue(outboxRef(outboxId), MONTH);
		String secondToken = recapLinkService.issue(outboxRef(outboxId), MONTH);

		for (int i = 0; i < 3; i++) {
			mockMvc.perform(get("/api/v1/userRecaps/links/{token}", firstToken))
				.andExpect(status().isFound());
		}
		mockMvc.perform(get("/api/v1/userRecaps/links/{token}", secondToken))
			.andExpect(status().isFound());
	}

	@Test
	@DisplayName("만료된 토큰은 410 RECAP_LINK_EXPIRED envelope으로 답한다")
	void returnsGoneForExpiredToken() throws Exception {
		long pubId = fixture.calculated(MONTH, 1, "FILES_READY");
		long outboxId = outboxId(pubId, RecapFileFixture.user(1));
		String rawToken = recapLinkService.issue(outboxRef(outboxId), MONTH);
		jdbcTemplate.update(
			"update p_recap_link set expires_at = now() - interval '1 second' where token_hash = ?",
			RecapLinkToken.sha256Hex(rawToken));

		mockMvc.perform(get("/api/v1/userRecaps/links/{token}", rawToken))
			.andExpect(status().isGone())
			.andExpect(jsonPath("$.code").value("RECAP_LINK_EXPIRED"))
			.andExpect(jsonPath("$.status").value(410))
			.andExpect(jsonPath("$.message").isNotEmpty());
	}

	@Test
	@DisplayName("없는 토큰이나 형식이 틀린 토큰은 모두 404 RECAP_LINK_NOT_FOUND envelope으로 답한다")
	void returnsNotFoundForMissingOrMalformedToken() throws Exception {
		String unknownValidFormat = RecapLinkToken.generate();

		mockMvc.perform(get("/api/v1/userRecaps/links/{token}", unknownValidFormat))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("RECAP_LINK_NOT_FOUND"))
			.andExpect(jsonPath("$.status").value(404));

		mockMvc.perform(get("/api/v1/userRecaps/links/{token}", "not-a-valid-token"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("RECAP_LINK_NOT_FOUND"))
			.andExpect(jsonPath("$.status").value(404));
	}

	@Test
	@DisplayName("기존 리캡 조회 경로(/api/v1/userRecaps/{userId})와 충돌하지 않는다")
	void doesNotConflictWithUserRecapQueryPath() throws Exception {
		fixture.calculated(MONTH, 1, "CALCULATED");
		UUID userId = RecapFileFixture.user(1);

		mockMvc.perform(get("/api/v1/userRecaps/{userId}", userId)
				.param("targetMonth", MONTH)
				.header("X-User-Id", userId.toString())
				.header("X-User-Role", "NORMAL"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("USER_RECAP_GET_SUCCESS"));
	}

	private long outboxId(long pubId, UUID userId) {
		return jdbcTemplate.queryForObject(
			"select id from p_recap_delivery_outbox where publication_id = ? and user_id = ?",
			Long.class, pubId, userId);
	}

	private RecapDeliveryOutbox outboxRef(long outboxId) {
		return entityManager.find(RecapDeliveryOutbox.class, outboxId);
	}
}
