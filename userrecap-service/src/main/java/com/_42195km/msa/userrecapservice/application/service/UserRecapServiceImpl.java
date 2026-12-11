package com._42195km.msa.userrecapservice.application.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.model.SummaryDetail;
import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;
import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;
import com._42195km.msa.userrecapservice.domain.repository.UserRecapRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class UserRecapServiceImpl implements UserRecapService {

	private final UserRecapRepository userRecapRepository;

	@Override
	@Transactional
	public void createMonthlyRecap(String targetMonth, Map<UUID, UserRunningStats> statsByUser) {
		// 모든 통계 항목을 한 트랜잭션에서 교체한다. 하나라도 실패하면 전부 이전 결과로 남는다.
		for (SummaryType summaryType : SummaryType.values()) {
			replaceRecaps(summaryType, targetMonth, statsByUser);
		}
	}

	private void replaceRecaps(SummaryType summaryType, String targetMonth,
		Map<UUID, UserRunningStats> statsByUser) {

		Map<UUID, Double> valueByUser = statsByUser.entrySet().stream()
			.collect(Collectors.toMap(Map.Entry::getKey, e -> summaryType.valueOf(e.getValue())));

		double average = valueByUser.values().stream()
			.mapToDouble(Double::doubleValue)
			.average()
			.orElse(0);

		Map<Double, Double> percentiles = summaryType.percentiles(valueByUser.values());

		List<Recap> recaps = valueByUser.entrySet().stream()
			.map(e -> Recap.of(e.getKey(), targetMonth,
				SummaryDetail.of(summaryType, e.getValue(), average, percentiles.get(e.getValue()))))
			.toList();

		// 같은 달을 다시 계산하면 이전 결과를 교체한다
		userRecapRepository.deleteByMonthAndName(targetMonth, summaryType.getName());
		userRecapRepository.saveAll(recaps);
	}
}
