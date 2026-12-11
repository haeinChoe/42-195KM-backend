package com._42195km.msa.userrecapservice.application.dto.client;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAlias;

import lombok.Builder;

@Builder
public record GetRunningRecordAppResponseDto(
	UUID id,
	UUID userId,
	double distance,
	double pace,
	// 러닝 기록 서비스에서는 이 값의 이름이 timer다
	@JsonAlias("timer") Duration duration,
	LocalDateTime createdAt
) {
}
