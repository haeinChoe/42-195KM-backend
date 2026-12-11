package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;

/**
 * 조회 스텝에서 모은 사용자별 합계를 계산 스텝들에 넘긴다.
 * 잡 실행 ID로 구분하고, 잡이 끝나면 지운다.
 */
@Component
public class RunningStatsStore {

	private final Map<Long, Map<UUID, UserRunningStats>> statsByJobExecution = new ConcurrentHashMap<>();

	public void add(Long jobExecutionId, GetRunningRecordAppResponseDto record) {
		statsByJobExecution
			.computeIfAbsent(jobExecutionId, id -> new ConcurrentHashMap<>())
			.merge(record.userId(), UserRunningStats.of(record.distance(), record.pace()), UserRunningStats::merge);
	}

	public Map<UUID, UserRunningStats> get(Long jobExecutionId) {
		return Collections.unmodifiableMap(statsByJobExecution.getOrDefault(jobExecutionId, Map.of()));
	}

	public void clear(Long jobExecutionId) {
		statsByJobExecution.remove(jobExecutionId);
	}
}
