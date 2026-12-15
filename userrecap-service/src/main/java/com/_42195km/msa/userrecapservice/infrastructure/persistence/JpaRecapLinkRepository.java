package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com._42195km.msa.userrecapservice.domain.model.RecapLink;
import com._42195km.msa.userrecapservice.domain.repository.RecapLinkRepository;

public interface JpaRecapLinkRepository extends JpaRepository<RecapLink, String>, RecapLinkRepository {

	@Override
	default Optional<RecapLink> findByTokenHash(String tokenHash) {
		return findById(tokenHash);
	}
}
