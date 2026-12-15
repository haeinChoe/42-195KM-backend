package com._42195km.msa.userrecapservice.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com._42195km.msa.userrecapservice.domain.model.Recap;

public interface UserRecapRepository {
	<S extends Recap> List<S> saveAll(Iterable<S> recaps);

	/** 그 달의 결과를 통계 항목과 관계없이 모두 지운다 (다른 달은 그대로) */
	void deleteByMonth(String targetMonth);

	/** 한 사용자의 한 달 결과 (통계 항목마다 한 행) */
	List<Recap> findByUserIdAndTargetMonth(UUID userId, String targetMonth);

	/**
	 * 여러 사용자의 한 달 결과를 쿼리 한 번으로 읽는다(파일 배치가 묶음 단위로 쓴다). 사용자마다 따로 읽으면 묶음 크기만큼
	 * 쿼리가 나간다. 결과가 없는 사용자는 돌려주는 목록에 나타나지 않는다.
	 */
	List<Recap> findByTargetMonthAndUserIdIn(String targetMonth, Collection<UUID> userIds);

	/** 한 사용자의 결과가 있는 월(yyyy-MM)을 최신순으로 */
	List<String> findTargetMonthsByUserId(UUID userId);
}
