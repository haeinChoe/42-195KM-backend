package com._42195km.msa.userrecapservice.application.service;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.regex.Pattern;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;

/** 요청으로 들어온 대상 월(yyyy-MM)을 검증한다. 계약의 pattern과 같은 규칙이다. */
public final class TargetMonth {

	private static final Pattern FORMAT = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])$");

	private TargetMonth() {
	}

	/** 올바른 월이면 그대로 돌려주고, 없거나 형식이 틀리면 400 비즈니스 예외를 던진다. */
	public static String validate(String targetMonth) {
		// YearMonth.parse는 "+12345-01" 같은 값도 받아 주므로 형식을 먼저 정규식으로 거른다
		if (targetMonth == null || !FORMAT.matcher(targetMonth).matches()) {
			throw CustomBusinessException.from(UserRecapServiceCode.INVALID_TARGET_MONTH);
		}
		return YearMonth.parse(targetMonth).toString();
	}

	/**
	 * 월에 속하는 기록의 생성 시각 범위: 그 달 1일 00:00 이상, 다음 달 1일 00:00 미만. 시각은 서울 기준이다.
	 * 러닝 기록의 createdAt은 서울 시각의 LocalDateTime으로 저장되므로 같은 기준으로 자른다.
	 */
	public static Range rangeOf(YearMonth month) {
		LocalDateTime start = month.atDay(1).atStartOfDay(RecapTimeZone.SEOUL).toLocalDateTime();
		LocalDateTime end = month.plusMonths(1).atDay(1).atStartOfDay(RecapTimeZone.SEOUL).toLocalDateTime();
		return new Range(start, end);
	}

	/** start 이상, end 미만 */
	public record Range(LocalDateTime start, LocalDateTime end) {
	}
}
