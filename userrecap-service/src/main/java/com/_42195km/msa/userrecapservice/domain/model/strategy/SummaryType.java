package com._42195km.msa.userrecapservice.domain.model.strategy;

import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToDoubleFunction;

import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;

import lombok.Getter;

/** 리포트의 통계 항목. 항목을 추가하려면 상수 한 줄만 더하면 된다. */
public enum SummaryType {
	// 거리는 클수록, 페이스(1km당 걸린 시간)는 작을수록 좋은 기록이다
	MONTHLY_CUMULATIVE_DISTANCE("누적 거리", UserRunningStats::totalDistance, Comparator.reverseOrder()),
	MONTHLY_AVERAGE_PACE("평균 페이스", UserRunningStats::averagePace, Comparator.naturalOrder());

	@Getter
	private final String name;
	private final ToDoubleFunction<UserRunningStats> metric;
	private final Comparator<Double> bestFirst;

	SummaryType(String name, ToDoubleFunction<UserRunningStats> metric, Comparator<Double> bestFirst) {
		this.name = name;
		this.metric = metric;
		this.bestFirst = bestFirst;
	}

	/** 저장된 표시 이름으로 항목을 찾는다. 모르는 이름이면 비어 있다. */
	public static Optional<SummaryType> fromName(String name) {
		return Arrays.stream(values()).filter(type -> type.name.equals(name)).findFirst();
	}

	public double valueOf(UserRunningStats stats) {
		return metric.applyAsDouble(stats);
	}

	/**
	 * 값별 상위 백분율(나보다 좋은 기록을 가진 사람의 비율, 1등은 0)을 구한다.
	 * 한 번만 정렬하므로 사용자 수 n에 대해 O(n log n)이다.
	 */
	public Map<Double, Double> percentiles(Collection<Double> values) {
		List<Double> sorted = values.stream().sorted(bestFirst).toList();
		Map<Double, Double> percentiles = new HashMap<>();
		for (int betterCount = 0; betterCount < sorted.size(); betterCount++) {
			// 같은 값이면 처음 나온 위치(나보다 좋은 사람 수)를 유지한다
			percentiles.putIfAbsent(sorted.get(betterCount), betterCount * 100.0 / sorted.size());
		}
		return percentiles;
	}
}
