package com._42195km.msa.userrecapservice.domain.repository;

import java.util.List;

import com._42195km.msa.userrecapservice.domain.model.Recap;

public interface UserRecapRepository {
	<S extends Recap> List<S> saveAll(Iterable<S> recaps);

	void deleteByMonthAndName(String targetMonth, String name);
}
