package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.userrecapservice.domain.repository.RecapFileTargetRepository;

import lombok.RequiredArgsConstructor;

/** RecapFileTargetRepository의 JPA 구현 */
@Component
@RequiredArgsConstructor
public class RecapFileTargetRepositoryImpl implements RecapFileTargetRepository {

	private final JpaRecapDeliveryOutboxRepository outboxRepository;

	@Override
	@Transactional(readOnly = true)
	public Optional<IdRange> findPendingIdRange(long publicationId) {
		JpaRecapDeliveryOutboxRepository.PendingIdRange range = outboxRepository.findPendingIdRange(publicationId);
		if (range == null || range.getMinId() == null || range.getMaxId() == null) {
			return Optional.empty();
		}
		return Optional.of(new IdRange(range.getMinId(), range.getMaxId()));
	}

	@Override
	@Transactional(readOnly = true)
	public long countPending(long publicationId) {
		return outboxRepository.countPending(publicationId);
	}

	/**
	 * 호출한 쪽의 트랜잭션 안에서만 실행한다(MANDATORY). 트랜잭션 없이 불리면 예외를 던진다: 워커의 DB 접근은 모두 명시한
	 * 짧은 트랜잭션 안에 있어야 하는데, 밖에서 몰래 불리면 연결이 업로드 동안 스레드에 묶일 수 있어서 조용히 넘어가지 않게 한다.
	 */
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public List<PendingTarget> findPendingTargets(long publicationId, long afterId, long maxId, int limit) {
		return outboxRepository.findPendingRows(publicationId, afterId, maxId, limit).stream()
			.map(row -> new PendingTarget(row.getId(), row.getUserId()))
			.toList();
	}

	/** 호출한 쪽의 트랜잭션 안에서만 실행한다(MANDATORY). 이유는 findPendingTargets와 같다 */
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public int markFilesUploaded(Collection<Long> outboxIds, LocalDateTime now) {
		if (outboxIds.isEmpty()) {
			return 0;
		}
		return outboxRepository.markFilesUploaded(outboxIds, now);
	}
}
