package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

import org.springframework.batch.item.ItemReader;
import org.springframework.retry.support.RetryTemplate;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.TargetMonth;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

import feign.FeignException;
import feign.RetryableException;
import lombok.extern.slf4j.Slf4j;

/**
 * 러닝 기록 API를 나눠 읽는다. 받은 것을 다 읽으면 "마지막으로 받은 기록 다음부터" 다시 요청한다.
 * 페이지 번호를 쓰지 않으므로, 읽는 도중에 기록이 삭제되거나 추가돼도 누락·중복이 생기지 않는다.
 * 커서를 ExecutionContext에 저장하지 않는다: 집계가 메모리에 있어서 재시작하면 처음부터 읽어야 한다.
 */
@Slf4j
public class RunningRecordApiReader implements ItemReader<GetRunningRecordAppResponseDto> {
	private final RunningRecordClient runningRecordClient;
	/** 조회 범위: startDate 이상, endDate(다음 달 1일 0시) 미만. 서울 시각이다 */
	private final LocalDateTime startDate;
	private final LocalDateTime endDate;
	private final int pageSize;

	/**
	 * 네트워크 오류와 5xx만 최대 3번 시도한다 (1초, 2초 간격).
	 * 4xx(잘못된 요청, 권한 없음)는 다시 보내도 결과가 같으므로 바로 실패시킨다.
	 */
	private final RetryTemplate retryTemplate = RetryTemplate.builder()
		.maxAttempts(3)
		.exponentialBackoff(1000, 2, 5000)
		.retryOn(RetryableException.class)
		.retryOn(FeignException.FeignServerException.class)
		.build();

	private Iterator<GetRunningRecordAppResponseDto> records = Collections.emptyIterator();
	/** 커서: 지금까지 받은 마지막 기록. 첫 요청 전에는 null */
	private GetRunningRecordAppResponseDto lastReceived;
	private boolean reachedLastPage = false;

	public RunningRecordApiReader(String targetMonth, RunningRecordClient runningRecordClient, int pageSize) {
		TargetMonth.Range range = TargetMonth.rangeOf(YearMonth.parse(targetMonth));
		this.startDate = range.start();
		this.endDate = range.end();
		this.runningRecordClient = runningRecordClient;
		this.pageSize = pageSize;
		log.info("러닝 기록 조회 범위: {} 이상 {} 미만", startDate, endDate);
	}

	@Override
	public GetRunningRecordAppResponseDto read() {
		if (!records.hasNext() && !reachedLastPage) {
			RunningRecordPage page = requestNextPage();
			List<GetRunningRecordAppResponseDto> content = page.content();
			// 응답을 받은 뒤에만 커서를 옮긴다. 요청이 실패하면 같은 위치에서 다시 요청할 수 있다
			if (!content.isEmpty()) {
				lastReceived = content.get(content.size() - 1);
			}
			records = content.iterator();
			reachedLastPage = page.last();
		}
		return records.hasNext() ? records.next() : null;
	}

	private RunningRecordPage requestNextPage() {
		LocalDateTime lastCreatedAt = lastReceived == null ? null : lastReceived.createdAt();
		UUID lastId = lastReceived == null ? null : lastReceived.id();
		// 조회는 몇 번을 보내도 데이터가 바뀌지 않으므로 같은 커서로 다시 요청해도 안전하다
		return retryTemplate.execute(context -> {
			if (context.getRetryCount() > 0) {
				log.warn("러닝 기록 API 재시도 {}회: {}",
					context.getRetryCount(), context.getLastThrowable().getMessage());
			}
			return runningRecordClient.findRunningRecords(startDate, endDate, lastCreatedAt, lastId, pageSize);
		});
	}
}
