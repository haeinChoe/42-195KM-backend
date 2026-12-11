package com._42195km.msa.userrecapservice.application.service;

import java.util.Map;
import java.util.UUID;

import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;

public interface UserRecapService {
	/** 해당 달의 모든 통계를 계산해 이전 결과와 교체한다. 전부 성공하거나 전부 실패한다. */
	void createMonthlyRecap(String targetMonth, Map<UUID, UserRunningStats> statsByUser);
}
