package com._42195km.msa.common.api;

import java.util.List;

import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import com._42195km.msa.common.code.CommonServiceCode;
import com._42195km.msa.common.code.ServiceCode;
import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;

public record ApiResponse<T>(
	String code,
	@JsonInclude(JsonInclude.Include.NON_NULL)
	T data,
	String message,
	int status
) {

	@Builder
	public ApiResponse {
	}

	public static ApiResponse<?> createValidationErrorResponse(MethodArgumentNotValidException e) {
		return createValidationErrorResponse(e.getBindingResult());
	}

	/** 바인딩 결과의 오류(필드 오류와 객체 오류)를 COM_010 envelope의 data 목록으로 옮긴다. */
	public static ApiResponse<?> createValidationErrorResponse(BindingResult bindingResult) {
		List<String> errorMessages = bindingResult.getAllErrors().stream()
			.map(error -> error instanceof FieldError fieldError
				? validationDetail(fieldError.getField(), fieldError.getRejectedValue(), fieldError.getDefaultMessage())
				: validationDetail(error.getObjectName(), null, error.getDefaultMessage()))
			.toList();
		return validationError(errorMessages);
	}

	/** 검증 실패(COM_010). 잘못된 필드마다 data에 메시지 하나가 들어간다. */
	public static ApiResponse<?> validationError(List<String> details) {
		return error(CommonServiceCode.METHOD_ARGUMENT_NOT_VALID, CommonServiceCode.METHOD_ARGUMENT_NOT_VALID.getStatus(),
			details);
	}

	/** data 목록의 한 항목. 기존 검증 오류 메시지와 같은 형식이다. */
	public static String validationDetail(String field, Object rejectedValue, String message) {
		return String.format("필드 - {%s} 입력값 - {%s} 메시지- {%s}", field, rejectedValue, message);
	}

	/** 오류 envelope. 코드의 상태가 아니라 예외가 가진 실제 상태를 쓰고 싶을 때 status를 따로 넘긴다. details가 비면 data를 생략한다. */
	public static ApiResponse<?> error(ServiceCode code, int status, List<String> details) {
		return ApiResponse.<List<String>>builder()
			.code(code.getCode())
			.data(details == null || details.isEmpty() ? null : details)
			.message(code.getMessage())
			.status(status)
			.build();
	}

	public static ApiResponse<?> error(ServiceCode code) {
		return error(code, code.getStatus(), null);
	}

	public static <T> ApiResponse<T> success(T data){
		return ApiResponse.<T>builder()
				.code(CommonServiceCode.SUCCESS.getCode())
				.message(CommonServiceCode.SUCCESS.getMessage())
				.data(data)
				.build();
	}

	public static <T> ApiResponse<T> success(T data, String message){
		return ApiResponse.<T>builder()
				.code(CommonServiceCode.SUCCESS.getCode())
				.data(data)
				.message(message)
				.build();
	}

}
