package com._42195km.msa.userrecapservice.application.service;

import java.util.Map;
import java.util.UUID;

import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;
import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;

public interface UserRecapService {
	void createUserRecap(SummaryType summaryType, String targetMonth, Map<UUID, UserRunningStats> statsByUser);
}
