package com._42195km.msa.userrecapservice.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com._42195km.msa.userrecapservice.domain.model.DeliveryStatus;

/**
 * 메일 발송 배치가 outbox 대상을 조회하고 발송 결과를 반영하는 포트.
 *
 * <p>발송 중 DB 커넥션을 점유하지 않도록 {@link #findDeliverableTargets}와 {@link #applyOutcomes}는
 * 호출한 쪽의 짧은 트랜잭션 안에서만 실행된다(트랜잭션이 없으면 예외).</p>
 */
public interface RecapDeliveryTargetRepository {

	Optional<IdRange> findDeliverableIdRange(long publicationId, boolean includeFailed);

	List<DeliveryTarget> findDeliverableTargets(long publicationId, long afterId, long maxId, boolean includeFailed,
		int limit);

	long countByStatus(long publicationId, DeliveryStatus status);

	void applyOutcomes(List<DeliveryOutcome> outcomes, LocalDateTime now);

	record IdRange(long min, long max) {
	}

	record DeliveryTarget(long id, UUID userId, int attemptCount) {
	}

	record DeliveryOutcome(
		long outboxId,
		DeliveryStatus status,
		int attemptCount,
		String providerMessageId,
		String lastError
	) {

		public static DeliveryOutcome sent(long outboxId, int attemptCount, String providerMessageId) {
			return new DeliveryOutcome(outboxId, DeliveryStatus.SENT, attemptCount, providerMessageId, null);
		}

		public static DeliveryOutcome failed(long outboxId, int attemptCount, String lastError) {
			return new DeliveryOutcome(outboxId, DeliveryStatus.FAILED, attemptCount, null, lastError);
		}

		public static DeliveryOutcome skipped(long outboxId, int attemptCount, String reason) {
			return new DeliveryOutcome(outboxId, DeliveryStatus.SKIPPED, attemptCount, null, reason);
		}
	}
}
