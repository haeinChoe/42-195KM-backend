package com._42195km.msa.userrecapservice;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com._42195km.msa.userrecapservice.application.service.UserRecapService;
import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;

/**
 * 리캡 조회 API(/api/v1/userRecaps/...)의 접근 제어와 응답 모양을 확인한다.
 * 게이트웨이가 넣어 주는 X-User-Id, X-User-Role 헤더를 직접 보내고, 결과는 서비스로 미리 만들어 둔다.
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@AutoConfigureMockMvc
class UserRecapApiTest {

	private static final String MONTH = "2025-03";

	private final UUID userA = UUID.randomUUID();
	private final UUID userB = UUID.randomUUID();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private UserRecapService userRecapService;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@BeforeEach
	void seed() {
		jdbcTemplate.update("delete from p_recap");
		// 한 달의 결과는 통째로 교체되므로, 월마다 모든 사용자를 한 번에 넣는다
		userRecapService.createMonthlyRecap(MONTH, Map.of(
			userA, new UserRunningStats(12.0, 10.0, 2),
			userB, new UserRunningStats(3.0, 6.0, 1)));
		userRecapService.createMonthlyRecap("2025-01", Map.of(userA, new UserRunningStats(1.0, 5.0, 1)));
		userRecapService.createMonthlyRecap("2025-02", Map.of(userA, new UserRunningStats(2.0, 5.0, 1)));
	}

	@Test
	@DisplayName("본인은 자기 리캡을 읽고, 응답은 계약의 envelope과 필드를 따른다")
	void ownerReadsOwnRecap() throws Exception {
		mockMvc.perform(recap(userA, MONTH, userA, "NORMAL"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("USER_RECAP_GET_SUCCESS"))
			.andExpect(jsonPath("$.status").value(200))
			.andExpect(jsonPath("$.message").isNotEmpty())
			.andExpect(jsonPath("$.data.userId").value(userA.toString()))
			.andExpect(jsonPath("$.data.targetMonth").value(MONTH))
			// 시각은 서울 오프셋(+09:00)을 붙여 내보낸다
			.andExpect(jsonPath("$.data.calculatedAt").value(matchesPattern("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?\\+09:00")))
			.andExpect(jsonPath("$.data.summaries.length()").value(2))
			// 항목 순서는 SummaryType 선언 순서로 고정이다
			.andExpect(jsonPath("$.data.summaries[0].type").value("MONTHLY_CUMULATIVE_DISTANCE"))
			.andExpect(jsonPath("$.data.summaries[0].name").value("누적 거리"))
			.andExpect(jsonPath("$.data.summaries[0].statistics").value(12.0))
			.andExpect(jsonPath("$.data.summaries[0].averageStatistics").value(7.5))
			.andExpect(jsonPath("$.data.summaries[0].userPercentile").value(0.0))
			.andExpect(jsonPath("$.data.summaries[1].type").value("MONTHLY_AVERAGE_PACE"))
			.andExpect(jsonPath("$.data.summaries[1].statistics").value(5.0))
			.andExpect(jsonPath("$.data.summaries[1].userPercentile").value(0.0));
	}

	@Test
	@DisplayName("다른 사용자의 리캡은 403 COM_011 envelope이다")
	void otherUserIsForbidden() throws Exception {
		mockMvc.perform(recap(userA, MONTH, userB, "NORMAL"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("COM_011"))
			.andExpect(jsonPath("$.message").value("권한 없음"))
			.andExpect(jsonPath("$.status").value(403))
			.andExpect(jsonPath("$.data").doesNotExist());
	}

	@Test
	@DisplayName("MASTER는 다른 사용자의 리캡도 읽는다 (역할 대소문자는 구분하지 않는다)")
	void masterReadsAnyonesRecap() throws Exception {
		mockMvc.perform(recap(userA, MONTH, UUID.randomUUID(), "MASTER"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.userId").value(userA.toString()));
		mockMvc.perform(recap(userA, MONTH, UUID.randomUUID(), "master"))
			.andExpect(status().isOk());
	}

	@Test
	@DisplayName("X-User-Id 헤더가 없으면(게이트웨이를 우회한 호출) 거절한다")
	void withoutIdentityHeadersIsForbidden() throws Exception {
		mockMvc.perform(get("/api/v1/userRecaps/{userId}", userA).param("targetMonth", MONTH))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("COM_011"));
		mockMvc.perform(get("/api/v1/userRecaps/{userId}/months", userA))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("COM_011"));
		// 역할만 있고 id가 없어도 MASTER가 아니면 거절한다
		mockMvc.perform(get("/api/v1/userRecaps/{userId}", userA).param("targetMonth", MONTH)
				.header("X-User-Role", "NORMAL"))
			.andExpect(status().isForbidden());
	}

	@Test
	@DisplayName("그 달의 리캡이 없으면 404 USER_RECAP_NOT_FOUND이다 (기록이 없는 사용자 포함)")
	void notFoundWhenNoRecap() throws Exception {
		mockMvc.perform(recap(userA, "2024-12", userA, "NORMAL"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("USER_RECAP_NOT_FOUND"))
			.andExpect(jsonPath("$.status").value(404));

		UUID noRecords = UUID.randomUUID();
		mockMvc.perform(recap(noRecords, MONTH, noRecords, "NORMAL"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("USER_RECAP_NOT_FOUND"));
	}

	@Test
	@DisplayName("targetMonth가 yyyy-MM이 아니면 400 envelope이다. 권한 검사가 먼저다")
	void invalidTargetMonthIsBadRequest() throws Exception {
		for (String bad : new String[] {"2025-13", "2025-3", "2025/03", "abc", "2025-03-01", "+12345-01"}) {
			mockMvc.perform(recap(userA, bad, userA, "NORMAL"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("RECAP_INVALID_TARGET_MONTH"))
				.andExpect(jsonPath("$.status").value(400));
		}

		// 남의 리캡이면 월이 틀려도 400이 아니라 403이다
		mockMvc.perform(recap(userA, "bad", userB, "NORMAL"))
			.andExpect(status().isForbidden());
	}

	@Test
	@DisplayName("targetMonth가 없으면 400 COM_014 envelope이고, data가 누락된 파라미터를 알려 준다")
	void missingTargetMonthIsBadRequest() throws Exception {
		mockMvc.perform(get("/api/v1/userRecaps/{userId}", userA).header("X-User-Id", userA).header("X-User-Role", "NORMAL"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("COM_014"))
			.andExpect(jsonPath("$.status").value(400))
			.andExpect(jsonPath("$.data[0]").value(containsString("targetMonth")))
			// Spring 기본 본문의 필드는 없다
			.andExpect(jsonPath("$.timestamp").doesNotExist())
			.andExpect(jsonPath("$.path").doesNotExist());
	}

	@Test
	@DisplayName("userId가 UUID가 아니면 400 COM_013 envelope이다")
	void malformedUserIdIsBadRequest() throws Exception {
		mockMvc.perform(get("/api/v1/userRecaps/{userId}", "not-a-uuid").param("targetMonth", MONTH)
				.header("X-User-Id", userA).header("X-User-Role", "NORMAL"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("COM_013"))
			.andExpect(jsonPath("$.status").value(400))
			.andExpect(jsonPath("$.data[0]").value(containsString("userId")))
			.andExpect(jsonPath("$.error").doesNotExist());
	}

	@Test
	@DisplayName("리캡이 있는 월을 최신순으로 돌려주고, 없으면 빈 목록이다")
	void listsMonthsNewestFirst() throws Exception {
		mockMvc.perform(months(userA, userA, "NORMAL"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("USER_RECAP_MONTHS_GET_SUCCESS"))
			.andExpect(jsonPath("$.status").value(200))
			.andExpect(jsonPath("$.data.months.length()").value(3))
			.andExpect(jsonPath("$.data.months[0]").value("2025-03"))
			.andExpect(jsonPath("$.data.months[1]").value("2025-02"))
			.andExpect(jsonPath("$.data.months[2]").value("2025-01"));

		// userB는 3월에만 있다
		mockMvc.perform(months(userB, userB, "NORMAL"))
			.andExpect(jsonPath("$.data.months.length()").value(1));

		UUID noRecords = UUID.randomUUID();
		mockMvc.perform(months(noRecords, noRecords, "NORMAL"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.months").isArray())
			.andExpect(jsonPath("$.data.months.length()").value(0));
	}

	@Test
	@DisplayName("월 목록도 본인 또는 MASTER만 읽는다")
	void monthsAreOwnerOrMasterOnly() throws Exception {
		mockMvc.perform(months(userA, userB, "NORMAL"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("COM_011"));
		mockMvc.perform(months(userA, UUID.randomUUID(), "MASTER"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.months.length()").value(3));
	}

	private MockHttpServletRequestBuilder recap(UUID target, String month, UUID requester, String role) {
		return get("/api/v1/userRecaps/{userId}", target).param("targetMonth", month)
			.header("X-User-Id", requester).header("X-User-Role", role);
	}

	private MockHttpServletRequestBuilder months(UUID target, UUID requester, String role) {
		return get("/api/v1/userRecaps/{userId}/months", target)
			.header("X-User-Id", requester).header("X-User-Role", role);
	}
}
