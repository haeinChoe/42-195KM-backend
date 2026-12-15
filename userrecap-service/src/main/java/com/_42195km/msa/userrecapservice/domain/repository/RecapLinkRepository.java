package com._42195km.msa.userrecapservice.domain.repository;

import java.util.List;
import java.util.Optional;

import com._42195km.msa.userrecapservice.domain.model.RecapLink;

/** 메일 리캡 열람 링크 저장소 포트 */
public interface RecapLinkRepository {

	Optional<RecapLink> findByTokenHash(String tokenHash);

	RecapLink save(RecapLink link);

	<S extends RecapLink> List<S> saveAll(Iterable<S> links);
}
