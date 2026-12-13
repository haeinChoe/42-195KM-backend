package com._42195km.msa.userrecapservice.domain.repository;

import java.util.Optional;

import com._42195km.msa.userrecapservice.domain.model.RecapPublication;

/** 월별 발행(RecapPublication) 조회 포트. 쓰기는 RecapPublicationWriter가 한다. */
public interface RecapPublicationRepository {

	Optional<RecapPublication> findByTargetMonth(String targetMonth);
}
