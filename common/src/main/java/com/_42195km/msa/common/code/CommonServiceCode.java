package com._42195km.msa.common.code;

import org.springframework.http.HttpStatus;

import lombok.Getter;

@Getter
public enum CommonServiceCode implements ServiceCode {
	// 정상 흐름
	SUCCESS("COM_001", "요청 성공", HttpStatus.OK),

	// 예외 흐름
	METHOD_ARGUMENT_NOT_VALID("COM_010", "Validation 실패", HttpStatus.BAD_REQUEST),
	FORBIDDEN("COM_011", "권한 없음", HttpStatus.FORBIDDEN),

	// 요청 형식·라우팅 오류 (GlobalExceptionHandler가 Spring MVC 예외를 옮겨 담는다)
	MESSAGE_NOT_READABLE("COM_012", "요청 본문을 읽을 수 없습니다", HttpStatus.BAD_REQUEST),
	TYPE_MISMATCH("COM_013", "요청 값의 형식이 올바르지 않습니다", HttpStatus.BAD_REQUEST),
	MISSING_REQUEST_VALUE("COM_014", "필수 요청 값이 없습니다", HttpStatus.BAD_REQUEST),
	METHOD_NOT_ALLOWED("COM_015", "지원하지 않는 HTTP 메서드입니다", HttpStatus.METHOD_NOT_ALLOWED),
	UNSUPPORTED_MEDIA_TYPE("COM_016", "지원하지 않는 Content-Type입니다", HttpStatus.UNSUPPORTED_MEDIA_TYPE),
	NOT_ACCEPTABLE("COM_017", "요청한 응답 형식(Accept)을 제공할 수 없습니다", HttpStatus.NOT_ACCEPTABLE),
	RESOURCE_NOT_FOUND("COM_018", "요청한 리소스를 찾을 수 없습니다", HttpStatus.NOT_FOUND),
	PAYLOAD_TOO_LARGE("COM_019", "요청 크기가 너무 큽니다", HttpStatus.PAYLOAD_TOO_LARGE),
	// 위에 따로 없는 4xx ErrorResponse/ResponseStatusException. 실제 상태 코드는 예외가 가진 값을 쓴다
	REQUEST_REJECTED("COM_020", "요청을 처리할 수 없습니다", HttpStatus.BAD_REQUEST),
	SERVICE_UNAVAILABLE("COM_021", "서비스를 일시적으로 사용할 수 없습니다", HttpStatus.SERVICE_UNAVAILABLE),
	// 잡히지 않은 모든 예외. 내부 메시지는 응답에 담지 않고 로그에만 남긴다
	INTERNAL_SERVER_ERROR("COM_099", "서버 내부 오류가 발생했습니다", HttpStatus.INTERNAL_SERVER_ERROR),
	;

	private final String code;
	private final String message;
	private final int status;

	/**
	 * 예외 종류를 모를 때 HTTP 상태만으로 고르는 공통 오류 코드.
	 * 5xx는 503만 따로 두고 나머지는 모두 COM_099, 4xx는 위에 따로 있는 상태만 구분하고 나머지는 COM_020이다.
	 */
	public static CommonServiceCode fromHttpStatus(int status) {
		if (status >= 500) {
			return status == HttpStatus.SERVICE_UNAVAILABLE.value() ? SERVICE_UNAVAILABLE : INTERNAL_SERVER_ERROR;
		}
		HttpStatus resolved = HttpStatus.resolve(status);
		if (resolved == null) {
			return REQUEST_REJECTED;
		}
		return switch (resolved) {
			case FORBIDDEN -> FORBIDDEN;
			case NOT_FOUND -> RESOURCE_NOT_FOUND;
			case METHOD_NOT_ALLOWED -> METHOD_NOT_ALLOWED;
			case NOT_ACCEPTABLE -> NOT_ACCEPTABLE;
			case PAYLOAD_TOO_LARGE -> PAYLOAD_TOO_LARGE;
			case UNSUPPORTED_MEDIA_TYPE -> UNSUPPORTED_MEDIA_TYPE;
			default -> REQUEST_REJECTED;
		};
	}

	CommonServiceCode(String code, String message, HttpStatus status) {
		this.code = code;
		this.message = message;
		this.status = status.value();
	}
}
