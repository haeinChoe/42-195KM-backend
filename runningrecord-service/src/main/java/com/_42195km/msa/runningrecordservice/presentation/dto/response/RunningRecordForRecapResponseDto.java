package com._42195km.msa.runningrecordservice.presentation.dto.response;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import com._42195km.msa.runningrecordservice.domain.model.RunningRecord;

/** 기간별 조회(월간 리캡 배치용) 응답. 언제 뛴 기록인지 알 수 있도록 createdAt을 포함한다. */
public record RunningRecordForRecapResponseDto(
	UUID id,
	UUID userId,
	double distance,
	double pace,
	Duration timer,
	LocalDateTime createdAt
) {
	public static RunningRecordForRecapResponseDto from(RunningRecord record) {
		return new RunningRecordForRecapResponseDto(
			record.getId(),
			record.getUserId(),
			record.getDistance(),
			record.getPace(),
			record.getTimer(),
			record.getCreatedAt()
		);
	}
}
