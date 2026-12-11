package com._42195km.msa.userrecapservice.domain.repository;

import java.util.List;
import java.util.UUID;

import com._42195km.msa.userrecapservice.domain.model.Recap;

public interface UserRecapRepository {
	<S extends Recap> List<S> saveAll(Iterable<S> recaps);

	void deleteByMonthAndName(String targetMonth, String name);

	/** 한 사용자의 한 달 결과 (통계 항목마다 한 행) */
	List<Recap> findByUserIdAndTargetMonth(UUID userId, String targetMonth);

	/** 한 사용자의 결과가 있는 월(yyyy-MM)을 최신순으로 */
	List<String> findTargetMonthsByUserId(UUID userId);
}
