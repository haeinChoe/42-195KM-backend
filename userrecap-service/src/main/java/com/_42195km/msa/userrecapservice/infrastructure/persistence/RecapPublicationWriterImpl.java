package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.time.LocalDateTime;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.RecapDeliveryJobGuard;
import com._42195km.msa.userrecapservice.domain.model.DeliveryStatus;
import com._42195km.msa.userrecapservice.domain.model.PublicationStatus;
import com._42195km.msa.userrecapservice.domain.model.RecapPublication;
import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileTargetRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;

import lombok.RequiredArgsConstructor;

/**
 * RecapPublicationWriter의 JPA 구현.
 * 모든 메서드는 MANDATORY이다. RecapBatchWriterImpl과 같이, 여기서 새 트랜잭션을 열면 "리캡과 outbox를 한 트랜잭션으로
 * 교체" 원칙이 깨지므로 호출한 쪽에 트랜잭션이 없으면 실행하지 않고 실패시킨다.
 */
@Component
@RequiredArgsConstructor
public class RecapPublicationWriterImpl implements RecapPublicationWriter {

	private final JpaRecapPublicationRepository publicationRepository;
	private final JpaRecapDeliveryOutboxRepository outboxRepository;
	private final RecapFileTargetRepository fileTargetRepository;
	private final RecapDeliveryTargetRepository deliveryTargetRepository;

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockForRecalculation(String targetMonth) {
		lockAndCheck(targetMonth);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public int replaceOutbox(String targetMonth) {
		// 이미 잠근 행을 다시 잠가 읽는다(같은 트랜잭션이므로 기다리지 않는다). 리캡을 저장하면서 영속성 컨텍스트를 비웠으므로
		// 앞에서 읽은 엔티티를 쓸 수 없고, 이 메서드만 불러도 발송이 시작된 달을 덮어쓰지 못하게 한다
		RecapPublication publication = lockAndCheck(targetMonth);

		// 기존 outbox를 지우고 새로 만든다. 사용자 구성이 달라졌을 수 있어 행 단위로 맞추지 않고 통째로 교체한다
		outboxRepository.deleteAllByPublicationId(publication.getId());
		LocalDateTime now = LocalDateTime.now();
		int recipientCount = outboxRepository.insertForUsersWithRecap(
			publication.getId(), targetMonth, DeliveryStatus.PENDING.name(), now);

		publication.markCalculated(recipientCount, now);
		return recipientCount;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void markFilesReady(String targetMonth) {
		// 행을 만들지 않고 잠근다: 계산되지 않은 달에 빈 발행을 만들어 FILES_READY로 만들면 안 된다
		RecapPublication publication = publicationRepository.findByTargetMonthForUpdate(targetMonth)
			.orElseThrow(() -> CustomBusinessException.from(UserRecapServiceCode.RECAP_NOT_CALCULATED));
		PublicationStatus status = publication.getStatus();
		if (status.isDeliveryStarted()) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_DELIVERY_ALREADY_STARTED);
		}
		if (status == PublicationStatus.FILES_READY) {
			return;
		}
		// 잠금을 잡은 뒤에 세어야 한다. 잠그기 전에 센 값은 재계산이 그 사이에 outbox를 바꿔도 알 수 없다
		long pending = fileTargetRepository.countPending(publication.getId());
		if (pending > 0) {
			throw new IllegalStateException("리캡 파일이 아직 올라가지 않은 발송 대상이 " + pending + "건 남아 있어 "
				+ "FILES_READY로 바꾸지 않았습니다 (처리 도중 재계산되었거나 일부 사용자의 리캡이 없을 수 있습니다): " + targetMonth);
		}
		publication.markFilesReady(LocalDateTime.now());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public long startDelivery(String targetMonth) {
		RecapPublication publication = RecapDeliveryJobGuard.requireDeliverable(
			publicationRepository.findByTargetMonthForUpdate(targetMonth));
		if (publication.getStatus() == PublicationStatus.FILES_READY) {
			publication.markDelivering(LocalDateTime.now());
		}
		return publication.getId();
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void completeDelivery(String targetMonth) {
		RecapPublication publication = RecapDeliveryJobGuard.requireDeliverable(
			publicationRepository.findByTargetMonthForUpdate(targetMonth));
		long pending = deliveryTargetRepository.countByStatus(publication.getId(), DeliveryStatus.PENDING);
		long failed = deliveryTargetRepository.countByStatus(publication.getId(), DeliveryStatus.FAILED);
		if (pending > 0 || failed > 0) {
			throw new IllegalStateException("발송 완료되지 않은 대상이 남아 있어 DELIVERING 상태를 유지합니다 "
				+ "(targetMonth=" + targetMonth + ", pending=" + pending + ", failed=" + failed + ")");
		}
		publication.markCompleted(LocalDateTime.now());
	}

	/** 행을 만들고(없으면) 잠근 뒤, 발송이 시작된 달이면 거절한다. 거절하면 호출한 트랜잭션이 롤백된다 */
	private RecapPublication lockAndCheck(String targetMonth) {
		publicationRepository.insertIfAbsent(targetMonth, PublicationStatus.CALCULATED.name(), LocalDateTime.now());
		RecapPublication publication = publicationRepository.findByTargetMonthForUpdate(targetMonth)
			.orElseThrow(() -> new IllegalStateException("발행 행을 만들었는데 찾을 수 없습니다: " + targetMonth));
		if (publication.getStatus().isDeliveryStarted()) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_ALREADY_DELIVERED);
		}
		return publication;
	}
}
