package com._42195km.msa.userrecapservice;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * GlobalExceptionHandler가 모든 오류를 envelope으로 바꾸는지 확인하기 위한 테스트 전용 컨트롤러.
 * userrecap의 실제 컨트롤러로는 만들 수 없는 오류(메서드 검증, ResponseStatusException 등)를 일으킨다.
 * error-test 프로필에서만 등록된다.
 */
@Profile("error-test")
@RestController
@RequestMapping("/test-only")
class ErrorTestController {

	record Body(@NotBlank String name) {
	}

	/** 처리되지 않으면 500이 되어야 하는 예외. 메시지에 든 문자열이 응답에 새어 나가면 안 된다 */
	static final String SECRET = "jdbc:postgresql://internal-db:5432/secret?password=hunter2";

	@ResponseStatus(HttpStatus.GONE)
	static class GoneException extends RuntimeException {
		GoneException() {
			super("gone internal detail");
		}
	}

	@GetMapping("/ok")
	String ok() {
		return "ok";
	}

	/** JSON으로만 만들 수 있는 응답(String은 어떤 Accept로도 써지므로 406 시험에 쓸 수 없다) */
	@GetMapping("/json")
	java.util.Map<String, Integer> json() {
		return java.util.Map.of("a", 1);
	}

	@GetMapping("/typed/{id}")
	String typed(@org.springframework.web.bind.annotation.PathVariable("id") long id) {
		return "ok";
	}

	@GetMapping("/required")
	String required(@RequestParam("size") int size) {
		return "ok";
	}

	@GetMapping("/header")
	String header(@RequestHeader("X-Required") String value) {
		return "ok";
	}

	/** 컨트롤러 파라미터의 제약 조건 -> HandlerMethodValidationException */
	@GetMapping("/method-validation")
	String methodValidation(@RequestParam("size") @Min(1) int size) {
		return "ok";
	}

	@PostMapping("/body")
	String body(@Valid @RequestBody Body body) {
		return "ok";
	}

	@GetMapping("/response-status")
	String responseStatus() {
		throw new ResponseStatusException(HttpStatus.CONFLICT, "internal reason that must not leak");
	}

	@GetMapping("/annotated-status")
	String annotatedStatus() {
		throw new GoneException();
	}

	@GetMapping("/boom")
	String boom() {
		throw new IllegalStateException(SECRET);
	}

	/** 클래스에 @Validated를 달면 AOP 방식 메서드 검증이 돈다 -> ConstraintViolationException(또는 MethodValidationException) */
	@Profile("error-test")
	@Validated
	@RestController
	@RequestMapping("/test-only/validated")
	static class ValidatedController {

		@GetMapping("/param")
		String param(@RequestParam("size") @Min(1) int size) {
			return "ok";
		}
	}
}
