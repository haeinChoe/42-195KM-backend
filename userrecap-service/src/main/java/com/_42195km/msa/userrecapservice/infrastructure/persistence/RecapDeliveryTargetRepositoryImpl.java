package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.userrecapservice.domain.model.DeliveryStatus;
import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository;

import lombok.RequiredArgsConstructor;

/**
 * {@link RecapDeliveryTargetRepository} 구현.
 * 발송 대상 읽기({@link #findDeliverableTargets})와 결과 반영({@link #applyOutcomes})은 호출한 쪽의
 * 짧은 트랜잭션 안에서만 동작하도록 MANDATORY 전파를 사용한다.
 */
@Repository
@RequiredArgsConstructor
public class RecapDeliveryTargetRepositoryImpl implements RecapDeliveryTargetRepository {

	private static final int MAX_ERROR_LENGTH = 500;
	private static final int MAX_MESSAGE_ID_LENGTH = 100;
	private static final List<String> PENDING_ONLY = List.of(DeliveryStatus.PENDING.name());
	private static final List<String> PENDING_OR_FAILED = List.of(DeliveryStatus.PENDING.name(),
		DeliveryStatus.FAILED.name());

	private final JpaRecapDeliveryOutboxRepository outboxRepository;
	private final JdbcTemplate jdbcTemplate;

	@Override
	public Optional<IdRange> findDeliverableIdRange(long publicationId, boolean includeFailed) {
		JpaRecapDeliveryOutboxRepository.PendingIdRange range = outboxRepository.findDeliverableIdRange(
			publicationId, statuses(includeFailed));
		if (range == null || range.getMinId() == null || range.getMaxId() == null) {
			return Optional.empty();
		}
		return Optional.of(new IdRange(range.getMinId(), range.getMaxId()));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public List<DeliveryTarget> findDeliverableTargets(long publicationId, long afterId, long maxId,
		boolean includeFailed, int limit) {
		return outboxRepository.findDeliverableRows(publicationId, afterId, maxId, statuses(includeFailed), limit)
			.stream()
			.map(r -> new DeliveryTarget(r.getId(), r.getUserId(), r.getAttemptCount()))
			.toList();
	}

	@Override
	public long countByStatus(long publicationId, DeliveryStatus status) {
		return outboxRepository.countByPublicationIdAndStatus(publicationId, status.name());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void applyOutcomes(List<DeliveryOutcome> outcomes, LocalDateTime now) {
		if (outcomes.isEmpty()) {
			return;
		}
		Timestamp ts = Timestamp.valueOf(now);
		List<DeliveryOutcome> sent = outcomes.stream()
			.filter(o -> o.status() == DeliveryStatus.SENT)
			.toList();
		List<DeliveryOutcome> notSent = outcomes.stream()
			.filter(o -> o.status() != DeliveryStatus.SENT)
			.toList();

		if (!sent.isEmpty()) {
			jdbcTemplate.batchUpdate("""
				update p_recap_delivery_outbox
				set status = ?, attempt_count = ?, provider_message_id = ?, last_error = null,
				    sent_at = ?, updated_at = ?
				where id = ?
				""", sent, sent.size(), (ps, o) -> {
				ps.setString(1, DeliveryStatus.SENT.name());
				ps.setInt(2, o.attemptCount());
				ps.setString(3, truncate(o.providerMessageId(), MAX_MESSAGE_ID_LENGTH));
				ps.setTimestamp(4, ts);
				ps.setTimestamp(5, ts);
				ps.setLong(6, o.outboxId());
			});
		}
		if (!notSent.isEmpty()) {
			jdbcTemplate.batchUpdate("""
				update p_recap_delivery_outbox
				set status = ?, attempt_count = ?, last_error = ?, updated_at = ?
				where id = ?
				""", notSent, notSent.size(), (ps, o) -> {
				ps.setString(1, o.status().name());
				ps.setInt(2, o.attemptCount());
				ps.setString(3, truncate(o.lastError(), MAX_ERROR_LENGTH));
				ps.setTimestamp(4, ts);
				ps.setLong(5, o.outboxId());
			});
		}
	}

	private static List<String> statuses(boolean includeFailed) {
		return includeFailed ? PENDING_OR_FAILED : PENDING_ONLY;
	}

	private static String truncate(String value, int maxLength) {
		if (value == null || value.length() <= maxLength) {
			return value;
		}
		return value.substring(0, maxLength);
	}
}
