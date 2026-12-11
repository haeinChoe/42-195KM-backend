package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collections;
import java.util.Iterator;

import org.springframework.batch.item.ItemReader;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

import lombok.extern.slf4j.Slf4j;

/** 러닝 기록 API를 한 페이지씩 읽는다. 현재 페이지를 다 읽으면 다음 페이지를 요청한다. */
@Slf4j
public class RunningRecordApiReader implements ItemReader<GetRunningRecordAppResponseDto> {
	private final RunningRecordClient runningRecordClient;
	/** 조회 범위: startDate 이상, endDate(다음 달 1일 0시) 미만 */
	private final LocalDateTime startDate;
	private final LocalDateTime endDate;
	private final int pageSize;

	private Iterator<GetRunningRecordAppResponseDto> records = Collections.emptyIterator();
	private int nextPage = 0;
	private boolean reachedLastPage = false;

	public RunningRecordApiReader(String targetMonth, RunningRecordClient runningRecordClient, int pageSize) {
		YearMonth yearMonth = YearMonth.parse(targetMonth);
		this.startDate = yearMonth.atDay(1).atStartOfDay();
		this.endDate = yearMonth.plusMonths(1).atDay(1).atStartOfDay();
		this.runningRecordClient = runningRecordClient;
		this.pageSize = pageSize;
		log.info("러닝 기록 조회 범위: {} 이상 {} 미만", startDate, endDate);
	}

	@Override
	public GetRunningRecordAppResponseDto read() {
		if (!records.hasNext() && !reachedLastPage) {
			RunningRecordPage page = runningRecordClient.findRunningRecords(startDate, endDate, nextPage++, pageSize);
			records = page.content().iterator();
			reachedLastPage = page.last();
		}
		return records.hasNext() ? records.next() : null;
	}
}
