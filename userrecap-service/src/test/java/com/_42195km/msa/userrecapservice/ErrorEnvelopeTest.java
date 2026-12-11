package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

import jakarta.servlet.RequestDispatcher;

/**
 * Spring 기본 오류 본문({timestamp, status, error, path}) 대신 모든 오류가 envelope({code, message, status[, data]})인지 확인한다.
 * common의 GlobalExceptionHandler를 실제 스프링 컨텍스트에서 시험한다(테스트 전용 컨트롤러 사용).
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@AutoConfigureMockMvc
@ActiveProfiles("error-test")
@ExtendWith(OutputCaptureExtension.class)
class ErrorEnvelopeTest {

	@Autowired
	private MockMvc mockMvc;

	/** envelope의 모양: code/message/status가 있고 Spring 기본 본문의 필드는 없다 */
	private ResultActions assertEnvelope(ResultActions result, int status, String code) throws Exception {
		return result
			.andExpect(status().is(status))
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(jsonPath("$.code").value(code))
			.andExpect(jsonPath("$.message").isNotEmpty())
			.andExpect(jsonPath("$.status").value(status))
			.andExpect(jsonPath("$.timestamp").doesNotExist())
			.andExpect(jsonPath("$.error").doesNotExist())
			.andExpect(jsonPath("$.path").doesNotExist());
	}

	@Test
	@DisplayName("잘못된 JSON 본문은 400 COM_012이고 파서의 메시지를 담지 않는다")
	void malformedJson() throws Exception {
		assertEnvelope(mockMvc.perform(post("/test-only/body").contentType(MediaType.APPLICATION_JSON).content("{bad")),
			400, "COM_012")
			.andExpect(jsonPath("$.data").doesNotExist())
			.andExpect(content().string(not(containsString("Unexpected"))))
			.andExpect(content().string(not(containsString("JSON parse"))));
	}

	@Test
	@DisplayName("경로 변수 타입이 틀리면 400 COM_013이고 data가 어느 값인지 알려 준다")
	void pathVariableTypeMismatch() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/typed/abc")), 400, "COM_013")
			.andExpect(jsonPath("$.data[0]").value(containsString("id")))
			.andExpect(jsonPath("$.data[0]").value(containsString("abc")));
	}

	@Test
	@DisplayName("쿼리 파라미터 타입이 틀리면 400 COM_013이다")
	void queryTypeMismatch() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/required").param("size", "x")), 400, "COM_013");
	}

	@Test
	@DisplayName("필수 파라미터나 헤더가 없으면 400 COM_014이다")
	void missingRequiredValues() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/required")), 400, "COM_014")
			.andExpect(jsonPath("$.data[0]").value(containsString("size")));
		assertEnvelope(mockMvc.perform(get("/test-only/header")), 400, "COM_014")
			.andExpect(jsonPath("$.data[0]").value(containsString("X-Required")));
	}

	@Test
	@DisplayName("본문 검증 실패는 예전과 같은 400 COM_010이다")
	void bodyValidation() throws Exception {
		assertEnvelope(mockMvc.perform(post("/test-only/body").contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\":\"\"}")), 400, "COM_010")
			.andExpect(jsonPath("$.data[0]").value(containsString("name")));
	}

	@Test
	@DisplayName("컨트롤러 파라미터의 제약 조건 위반(HandlerMethodValidationException)은 400 COM_010이다")
	void methodValidation() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/method-validation").param("size", "0")), 400, "COM_010")
			.andExpect(jsonPath("$.data[0]").value(containsString("size")));
	}

	@Test
	@DisplayName("@Validated 컨트롤러의 제약 조건 위반(ConstraintViolationException)도 400 COM_010이다")
	void constraintViolation() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/validated/param").param("size", "0")), 400, "COM_010")
			.andExpect(jsonPath("$.data[0]").value(containsString("size")));
	}

	@Test
	@DisplayName("지원하지 않는 메서드는 405 COM_015이고 Allow 헤더를 유지한다")
	void methodNotAllowed() throws Exception {
		assertEnvelope(mockMvc.perform(post("/test-only/ok")), 405, "COM_015")
			.andExpect(header().string("Allow", containsString("GET")));
	}

	@Test
	@DisplayName("지원하지 않는 Content-Type은 415 COM_016이다")
	void unsupportedMediaType() throws Exception {
		assertEnvelope(mockMvc.perform(post("/test-only/body").contentType(MediaType.TEXT_PLAIN).content("x")),
			415, "COM_016")
			.andExpect(header().exists("Accept"));
	}

	@Test
	@DisplayName("제공할 수 없는 Accept는 406 COM_017이고 본문은 그래도 JSON이다")
	void notAcceptable() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/json").accept(MediaType.APPLICATION_XML)), 406, "COM_017");
	}

	@Test
	@DisplayName("없는 경로는 404 COM_018이다 (브라우저처럼 Accept: text/html이어도 JSON이다)")
	void unknownPath() throws Exception {
		assertEnvelope(mockMvc.perform(get("/no/such/path")), 404, "COM_018");
		assertEnvelope(mockMvc.perform(get("/no/such/path").accept(MediaType.TEXT_HTML)), 404, "COM_018");
	}

	@Test
	@DisplayName("ResponseStatusException은 상태를 유지하고 사유 문구는 담지 않는다")
	void responseStatusException() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/response-status")), 409, "COM_020")
			.andExpect(content().string(not(containsString("must not leak"))));
	}

	@Test
	@DisplayName("@ResponseStatus를 단 예외도 상태를 유지한다")
	void annotatedStatusException() throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/annotated-status")), 410, "COM_020")
			.andExpect(content().string(not(containsString("internal detail"))));
	}

	@Test
	@DisplayName("잡히지 않은 예외는 500 COM_099이고 내부 메시지는 응답에 없고 로그에 스택 트레이스가 남는다")
	void unexpectedException(CapturedOutput output) throws Exception {
		assertEnvelope(mockMvc.perform(get("/test-only/boom")), 500, "COM_099")
			.andExpect(content().string(not(containsString("hunter2"))))
			.andExpect(content().string(not(containsString("IllegalStateException"))));
		assertThat(output.getAll()).contains("IllegalStateException").contains("hunter2").contains("ErrorTestController.boom");
	}

	@Test
	@DisplayName("컨트롤러 밖(서블릿 필터, 컨테이너)에서 sendError로 나는 오류가 가는 /error도 envelope이다")
	void errorEndpointFallbackIsEnvelope() throws Exception {
		// 컨테이너가 /error로 전달할 때 채워 주는 요청 속성을 직접 넣어 BasicErrorController를 부른다
		assertEnvelope(mockMvc.perform(get("/error").accept(MediaType.APPLICATION_JSON)
			.requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
			.requestAttr(RequestDispatcher.ERROR_MESSAGE, "internal detail that must not leak")), 404, "COM_018")
			.andExpect(content().string(not(containsString("internal detail"))));
		assertEnvelope(mockMvc.perform(get("/error").accept(MediaType.APPLICATION_JSON)
			.requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)), 503, "COM_021");
	}

	@Test
	@DisplayName("정상 응답은 그대로다")
	void successIsUnchanged() throws Exception {
		mockMvc.perform(get("/test-only/ok")).andExpect(status().isOk()).andExpect(MockMvcResultMatchers.content().string("ok"));
	}
}
