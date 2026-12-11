package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Iterator;

import org.springframework.batch.item.ItemReader;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

import lombok.extern.slf4j.Slf4j;

@Slf4j
public class RunningRecordApiReader implements ItemReader<GetRunningRecordAppResponseDto> {
	private final RunningRecordClient runningRecordClient;
	/** 조회 범위: startDate 이상, endDate(다음 달 1일 0시) 미만 */
	private final LocalDateTime startDate;
	private final LocalDateTime endDate;

	private Iterator<GetRunningRecordAppResponseDto> records;

	public RunningRecordApiReader(String targetMonth, RunningRecordClient runningRecordClient) {
		YearMonth yearMonth = YearMonth.parse(targetMonth);
		this.startDate = yearMonth.atDay(1).atStartOfDay();
		this.endDate = yearMonth.plusMonths(1).atDay(1).atStartOfDay();
		this.runningRecordClient = runningRecordClient;
		log.info("러닝 기록 조회 범위: {} 이상 {} 미만", startDate, endDate);
	}

	@Override
	public GetRunningRecordAppResponseDto read() {
		if (records == null) {
			records = runningRecordClient.findAllRunningRecords(startDate, endDate).iterator();
		}
		return records.hasNext() ? records.next() : null;
	}
}
