package com._42195km.msa.user.presentation.controller;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com._42195km.msa.user.application.service.UserService;
import com.fasterxml.jackson.databind.ObjectMapper;

@WebMvcTest(
	controllers = InternalUserController.class,
	properties = {"server.port=0", "spring.config.import="}
)
class InternalUserControllerTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private UserService userService;

	@Test
	@DisplayName("내부 이메일 일괄 조회는 userId -> email 맵을 반환한다")
	void returnsEmailsMap() throws Exception {
		UUID u1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
		UUID u2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
		when(userService.getEmailsByUserIds(List.of(u1, u2)))
			.thenReturn(Map.of(u1, "runner1@example.com"));

		mvc.perform(post("/internal/users/emails")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("userIds", List.of(u1, u2)))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("S_USER_FIND_EMAILS"))
			.andExpect(jsonPath("$.data['" + u1 + "']").value("runner1@example.com"))
			.andExpect(jsonPath("$.data['" + u2 + "']").doesNotExist());
	}

	@Test
	@DisplayName("빈 userIds 목록도 200 빈 맵으로 응답한다")
	void handlesEmptyUserIds() throws Exception {
		when(userService.getEmailsByUserIds(List.of())).thenReturn(Map.of());

		mvc.perform(post("/internal/users/emails")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"userIds\":[]}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("S_USER_FIND_EMAILS"))
			.andExpect(jsonPath("$.data").isEmpty());
	}

	@Test
	@DisplayName("1000건을 초과하면 400으로 거절한다")
	void rejectsOver1000UserIds() throws Exception {
		List<UUID> tooMany = Collections.nCopies(1001, UUID.fromString("00000000-0000-0000-0000-000000000001"));

		mvc.perform(post("/internal/users/emails")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("userIds", tooMany))))
			.andExpect(status().isBadRequest());

		verifyNoInteractions(userService);
	}
}
