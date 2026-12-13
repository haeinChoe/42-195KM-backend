package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.time.LocalDateTime;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.domain.model.DeliveryStatus;
import com._42195km.msa.userrecapservice.domain.model.PublicationStatus;
import com._42195km.msa.userrecapservice.domain.model.RecapPublication;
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
