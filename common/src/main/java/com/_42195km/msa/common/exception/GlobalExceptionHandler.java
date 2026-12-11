package com._42195km.msa.common.exception;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.TypeMismatchException;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.Nullable;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.MethodValidationException;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com._42195km.msa.common.api.ApiResponse;
import com._42195km.msa.common.code.CommonServiceCode;
import com._42195km.msa.common.code.ServiceCode;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import lombok.extern.slf4j.Slf4j;

/**
 * 컨트롤러에서 나온 예외를 프로젝트 envelope(code, message, status[, data])로 바꾼다.
 *
 * <p>ResponseEntityExceptionHandler를 상속한 이유: Spring MVC가 던지는 예외(405, 415, 400 계열, 404 등 약 20종)를
 * 한 클래스가 이미 다 받고, 각 예외의 상태 코드와 헤더(405의 Allow, 415의 Accept 등)도 Spring이 정해 준다.
 * 직접 하나씩 @ExceptionHandler를 쓰면 새 버전에서 추가되는 예외(예: 6.1의 HandlerMethodValidationException,
 * NoResourceFoundException)가 조용히 빠진다. 그래서 응답 본문을 만드는 handleExceptionInternal 한 곳만 바꿔
 * Spring이 기본으로 만드는 ProblemDetail 대신 envelope을 내보낸다. 예외 → 코드 목록은 CommonServiceCode를 본다.</p>
 *
 * <p>이 핸들러에 걸리지 않는 오류(서블릿 필터, 컨테이너가 컨트롤러 앞에서 내는 오류)는
 * {@link GlobalErrorAttributes}가 /error 응답을 같은 모양으로 맞춘다.</p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	@ExceptionHandler(value = {CustomBusinessException.class})
	public ResponseEntity<ApiResponse<?>> handleBusinessException(CustomBusinessException e) {
		return ResponseEntity
			.status(e.getCode().getStatus())
			.body(ApiResponse.builder()
				.code(e.getCode().getCode())
				.message(e.getCode().getMessage())
				.status(e.getCode().getStatus())
				.build());
	}

	/** @Valid @RequestBody 검증 실패. 응답은 예전과 같다(COM_010, 필드마다 data 한 줄). */
	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
		HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		return handleExceptionInternal(ex, ApiResponse.createValidationErrorResponse(ex), headers, status, request);
	}

	/** @ModelAttribute 바인딩 검증 실패. 기본 처리기가 없어서 그대로 두면 500이 된다. */
	@ExceptionHandler(BindException.class)
	public ResponseEntity<Object> handleBindException(BindException ex, WebRequest request) {
		return handleExceptionInternal(ex, ApiResponse.createValidationErrorResponse(ex.getBindingResult()),
			new HttpHeaders(), HttpStatus.BAD_REQUEST, request);
	}

	/** 컨트롤러 파라미터(@RequestParam, @PathVariable 등)에 붙인 제약 조건 위반 (Spring 6.1+의 메서드 검증). */
	@Override
	protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
		HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		return handleExceptionInternal(ex, ApiResponse.validationError(details(ex.getParameterValidationResults())),
			headers, status, request);
	}

	/** @Validated 빈의 메서드 검증 (Spring이 ConstraintViolation을 바꿔 던지는 경우). 반환값 검증은 서버 쪽 문제라 500이다. */
	@Override
	protected ResponseEntity<Object> handleMethodValidationException(MethodValidationException ex,
		HttpHeaders headers, HttpStatus status, WebRequest request) {
		if (ex.isForReturnValue()) {
			return handleExceptionInternal(ex, null, headers, HttpStatus.INTERNAL_SERVER_ERROR, request);
		}
		return handleExceptionInternal(ex, ApiResponse.validationError(details(ex.getParameterValidationResults())),
			headers, HttpStatus.BAD_REQUEST, request);
	}

	/** @Validated 빈의 메서드 검증 (jakarta 예외 그대로). */
	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<Object> handleConstraintViolation(ConstraintViolationException ex, WebRequest request) {
		List<String> details = new ArrayList<>();
		for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
			details.add(ApiResponse.validationDetail(lastNode(violation.getPropertyPath()),
				violation.getInvalidValue(), violation.getMessage()));
		}
		return handleExceptionInternal(ex, ApiResponse.validationError(details), new HttpHeaders(),
			HttpStatus.BAD_REQUEST, request);
	}

	/**
	 * 위에서 잡히지 않은 모든 예외. 스택 트레이스는 로그에만 남기고 응답에는 내부 메시지를 담지 않는다.
	 * Spring MVC 예외는 부모 클래스의 처리기가 더 구체적이라 먼저 선택되므로 여기까지 오지 않는다.
	 */
	@ExceptionHandler(Exception.class)
	public ResponseEntity<Object> handleUnexpectedException(Exception ex, WebRequest request) {
		// @ResponseStatus를 단 예외는 원래 그 상태로 응답했으므로 상태는 유지한다 (이 핸들러가 없으면 Spring이 그렇게 처리했을 것이다)
		ResponseStatus annotated = AnnotatedElementUtils.findMergedAnnotation(ex.getClass(), ResponseStatus.class);
		HttpStatusCode status = annotated != null ? annotated.code() : HttpStatus.INTERNAL_SERVER_ERROR;
		return handleExceptionInternal(ex, null, new HttpHeaders(), status, request);
	}

	/** Spring MVC 예외가 모두 거치는 곳. 본문을 envelope으로 바꾼다. 헤더(Allow, Accept 등)와 상태는 그대로 쓴다. */
	@Override
	protected ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body,
		HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
		if (statusCode.is5xxServerError()) {
			log.error("요청 처리 중 예외 (status={}, {})", statusCode.value(), request.getDescription(false), ex);
		} else {
			log.debug("요청 오류 (status={}, {}): {}", statusCode.value(), request.getDescription(false), ex.toString());
		}
		Object envelope = body instanceof ApiResponse<?> ? body : toEnvelope(ex, statusCode);
		// 요청의 Accept가 JSON이 아니어도(예: text/html) 오류 본문이 다시 406으로 바뀌지 않도록 형식을 고정한다
		HttpHeaders responseHeaders = new HttpHeaders();
		responseHeaders.putAll(headers);
		responseHeaders.setContentType(MediaType.APPLICATION_JSON);
		return super.handleExceptionInternal(ex, envelope, responseHeaders, statusCode, request);
	}

	private static ApiResponse<?> toEnvelope(Exception ex, HttpStatusCode status) {
		return ApiResponse.error(serviceCodeOf(ex, status), status.value(), detailsOf(ex));
	}

	private static ServiceCode serviceCodeOf(Exception ex, HttpStatusCode status) {
		// 5xx는 예외 종류와 관계없이 내부 오류다 (MissingPathVariableException처럼 이름은 "누락"이어도 서버 설정 오류이다)
		if (status.is4xxClientError()) {
			if (ex instanceof HttpMessageNotReadableException) {
				return CommonServiceCode.MESSAGE_NOT_READABLE;
			}
			if (ex instanceof TypeMismatchException) {
				return CommonServiceCode.TYPE_MISMATCH;
			}
			if (ex instanceof ServletRequestBindingException || ex instanceof MissingServletRequestPartException) {
				return CommonServiceCode.MISSING_REQUEST_VALUE;
			}
		}
		return CommonServiceCode.fromHttpStatus(status.value());
	}

	/** 어느 값이 문제인지 알려 주는 data 목록. 내부 정보가 섞일 수 있는 예외(본문 파싱 등)는 비워 둔다. */
	private static List<String> detailsOf(Exception ex) {
		if (ex instanceof MethodArgumentTypeMismatchException e) {
			return List.of(typeMismatchDetail(e.getName(), e.getValue(), e.getRequiredType()));
		}
		if (ex instanceof TypeMismatchException e) {
			return List.of(typeMismatchDetail(e.getPropertyName(), e.getValue(), e.getRequiredType()));
		}
		if (ex instanceof MissingServletRequestParameterException e) {
			return List.of(missingDetail(e.getParameterName(), "필수 요청 파라미터입니다"));
		}
		if (ex instanceof MissingRequestHeaderException e) {
			return List.of(missingDetail(e.getHeaderName(), "필수 요청 헤더입니다"));
		}
		if (ex instanceof MissingServletRequestPartException e) {
			return List.of(missingDetail(e.getRequestPartName(), "필수 요청 파트입니다"));
		}
		return List.of();
	}

	private static String typeMismatchDetail(@Nullable String name, @Nullable Object value, @Nullable Class<?> requiredType) {
		String type = requiredType == null ? "올바른" : requiredType.getSimpleName();
		return ApiResponse.validationDetail(name, value, type + " 형식이어야 합니다");
	}

	private static String missingDetail(String name, String message) {
		return String.format("필드 - {%s} 메시지- {%s}", name, message);
	}

	private static List<String> details(List<ParameterValidationResult> results) {
		List<String> details = new ArrayList<>();
		for (ParameterValidationResult result : results) {
			if (result instanceof ParameterErrors errors) {
				// @Valid 객체 파라미터: 필드 오류마다 한 줄 (객체 수준 오류는 파라미터 이름으로)
				for (FieldError error : errors.getFieldErrors()) {
					details.add(ApiResponse.validationDetail(error.getField(), error.getRejectedValue(),
						error.getDefaultMessage()));
				}
				errors.getGlobalErrors().forEach(error -> details.add(
					ApiResponse.validationDetail(parameterName(result), null, error.getDefaultMessage())));
			} else {
				result.getResolvableErrors().forEach(error -> details.add(
					ApiResponse.validationDetail(parameterName(result), result.getArgument(), error.getDefaultMessage())));
			}
		}
		return details;
	}

	private static String parameterName(ParameterValidationResult result) {
		String name = result.getMethodParameter().getParameterName();
		return name != null ? name : "arg" + result.getMethodParameter().getParameterIndex();
	}

	private static String lastNode(Path path) {
		String name = null;
		for (Path.Node node : path) {
			name = node.getName();
		}
		return name;
	}
}
