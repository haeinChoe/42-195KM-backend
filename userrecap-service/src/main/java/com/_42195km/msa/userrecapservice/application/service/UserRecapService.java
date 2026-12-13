package com._42195km.msa.userrecapservice.application.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;

public interface UserRecapService {
	/**
	 * 해당 달의 모든 통계를 계산해 이전 결과와 교체하고, 그 달의 발송 대기열(outbox)도 함께 다시 만든다.
	 * 전부 성공하거나 전부 실패한다. 이미 발송이 시작된 달이면(DELIVERING, COMPLETED) 아무것도 바꾸지 않고
	 * 409 비즈니스 예외(RECAP_ALREADY_DELIVERED)를 던진다.
	 */
	void createMonthlyRecap(String targetMonth, Map<UUID, UserRunningStats> statsByUser);

	/**
	 * userId의 해당 월 결과(통계 항목마다 한 행)를 조회한다.
	 * 요청자 본인이거나 MASTER가 아니면 403, 결과가 없으면 404 비즈니스 예외를 던진다.
	 */
	List<Recap> getUserRecap(UUID requesterId, String requesterRole, UUID userId, String targetMonth);

	/**
	 * userId의 결과가 있는 월(yyyy-MM)을 최신순으로 조회한다. 없으면 빈 목록이다.
	 * 요청자 본인이거나 MASTER가 아니면 403 비즈니스 예외를 던진다.
	 */
	List<String> getRecapMonths(UUID requesterId, String requesterRole, UUID userId);
}
