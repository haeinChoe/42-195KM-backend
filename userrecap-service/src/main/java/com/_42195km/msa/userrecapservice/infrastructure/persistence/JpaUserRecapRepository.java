package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.repository.UserRecapRepository;

public interface JpaUserRecapRepository extends JpaRepository<Recap, UUID>, UserRecapRepository {

	@Override
	@Modifying
	@Query("delete from Recap r where r.targetMonth = :targetMonth")
	void deleteByMonth(@Param("targetMonth") String targetMonth);

	/** IN 목록은 묶음 크기(chunk-size, 수백)라서 PostgreSQL의 바인드 파라미터 한도(약 3만 2천)에 닿지 않는다 */
	@Override
	@Query("select r from Recap r where r.targetMonth = :targetMonth and r.userId in :userIds")
	List<Recap> findByTargetMonthAndUserIdIn(@Param("targetMonth") String targetMonth,
		@Param("userIds") Collection<UUID> userIds);

	@Override
	@Query("select distinct r.targetMonth from Recap r where r.userId = :userId order by r.targetMonth desc")
	List<String> findTargetMonthsByUserId(@Param("userId") UUID userId);
}
