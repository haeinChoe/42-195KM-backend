package com._42195km.msa.userrecapservice.infrastructure.persistence;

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
	@Query("delete from Recap r where r.targetMonth = :targetMonth and r.recapDetail.name = :name")
	void deleteByMonthAndName(@Param("targetMonth") String targetMonth, @Param("name") String name);
}
