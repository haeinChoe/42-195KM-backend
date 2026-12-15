package com._42195km.msa.userrecapservice.application.exception;

import org.springframework.http.HttpStatus;

import com._42195km.msa.common.code.ServiceCode;

import lombok.Getter;

/** 리캡 API의 응답 코드. 코드 문자열과 메시지는 api-contract/openapi.yaml 과 같아야 한다. */
@Getter
public enum UserRecapServiceCode implements ServiceCode {
	// 정상 흐름
	RECAP_JOB_ACCEPTED("RECAP_JOB_ACCEPTED", "리캡 작업이 시작되었습니다.", HttpStatus.ACCEPTED),
	RECAP_FILE_JOB_ACCEPTED("RECAP_FILE_JOB_ACCEPTED", "리캡 파일 작업이 시작되었습니다.", HttpStatus.ACCEPTED),
	RECAP_DELIVERY_JOB_ACCEPTED("RECAP_DELIVERY_JOB_ACCEPTED", "리캡 메일 발송 작업이 시작되었습니다.", HttpStatus.ACCEPTED),
	RECAP_JOB_GET_SUCCESS("RECAP_JOB_GET_SUCCESS", "리캡 작업 정보를 가져왔습니다.", HttpStatus.OK),
	USER_RECAP_GET_SUCCESS("USER_RECAP_GET_SUCCESS", "리캡을 가져왔습니다.", HttpStatus.OK),
	USER_RECAP_MONTHS_GET_SUCCESS("USER_RECAP_MONTHS_GET_SUCCESS", "리캡이 있는 월 목록을 가져왔습니다.", HttpStatus.OK),

	// 예외 흐름
	INVALID_TARGET_MONTH("RECAP_INVALID_TARGET_MONTH", "targetMonth는 yyyy-MM 형식의 월이어야 합니다.", HttpStatus.BAD_REQUEST),
	RECAP_JOB_ALREADY_RUNNING("RECAP_JOB_ALREADY_RUNNING", "해당 월의 리캡 작업이 이미 실행 중입니다.", HttpStatus.CONFLICT),
	RECAP_ALREADY_DELIVERED("RECAP_ALREADY_DELIVERED", "해당 월은 이미 발송이 시작되어 다시 계산할 수 없습니다.", HttpStatus.CONFLICT),
	RECAP_FILE_JOB_ALREADY_RUNNING("RECAP_FILE_JOB_ALREADY_RUNNING", "해당 월의 리캡 파일 작업이 이미 실행 중입니다.", HttpStatus.CONFLICT),
	RECAP_DELIVERY_JOB_ALREADY_RUNNING("RECAP_DELIVERY_JOB_ALREADY_RUNNING", "해당 월의 리캡 메일 발송 작업이 이미 실행 중입니다.", HttpStatus.CONFLICT),
	RECAP_NOT_CALCULATED("RECAP_NOT_CALCULATED", "해당 월의 리캡이 아직 계산되지 않았습니다.", HttpStatus.CONFLICT),
	RECAP_FILES_NOT_READY("RECAP_FILES_NOT_READY", "해당 월의 리캡 파일이 아직 준비되지 않았습니다.", HttpStatus.CONFLICT),
	RECAP_DELIVERY_ALREADY_STARTED("RECAP_DELIVERY_ALREADY_STARTED", "해당 월은 이미 발송이 시작되어 리캡 파일을 다시 만들 수 없습니다.", HttpStatus.CONFLICT),
	RECAP_DELIVERY_ALREADY_COMPLETED("RECAP_DELIVERY_ALREADY_COMPLETED", "해당 월의 리캡 메일 발송이 이미 완료되었습니다.", HttpStatus.CONFLICT),
	RECAP_JOB_EXECUTION_NOT_FOUND("RECAP_JOB_EXECUTION_NOT_FOUND", "존재하지 않는 리캡 작업입니다.", HttpStatus.NOT_FOUND),
	USER_RECAP_NOT_FOUND("USER_RECAP_NOT_FOUND", "해당 월의 리캡이 없습니다.", HttpStatus.NOT_FOUND),
	RECAP_LINK_NOT_FOUND("RECAP_LINK_NOT_FOUND", "유효하지 않은 리캡 열람 링크입니다.", HttpStatus.NOT_FOUND),
	RECAP_LINK_EXPIRED("RECAP_LINK_EXPIRED", "만료된 리캡 열람 링크입니다.", HttpStatus.GONE),
	;

	private final String code;
	private final String message;
	private final int status;

	UserRecapServiceCode(String code, String message, HttpStatus status) {
		this.code = code;
		this.message = message;
		this.status = status.value();
	}
}
