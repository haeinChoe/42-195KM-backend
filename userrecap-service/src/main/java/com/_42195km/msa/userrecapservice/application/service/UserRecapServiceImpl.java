package com._42195km.msa.userrecapservice.application.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.common.code.CommonServiceCode;
import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.model.SummaryDetail;
import com._42195km.msa.userrecapservice.domain.model.UserRunningStats;
import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;
import com._42195km.msa.userrecapservice.domain.repository.RecapBatchWriter;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;
import com._42195km.msa.userrecapservice.domain.repository.UserRecapRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class UserRecapServiceImpl implements UserRecapService {

	private static final String MASTER_ROLE = "MASTER";

	private final UserRecapRepository userRecapRepository;
	private final RecapBatchWriter recapBatchWriter;
	private final RecapPublicationWriter recapPublicationWriter;

	@Override
	@Transactional
	public void createMonthlyRecap(String targetMonth, Map<UUID, UserRunningStats> statsByUser) {
		// 모든 통계 항목과 발송 대기열(outbox)을 한 트랜잭션에서 교체한다. 하나라도 실패하면 전부 이전 결과로 남는다.
		// 발송이 시작된 달이면 여기서 막는다. 리캡을 지우고 쓰기 전에 발행 행을 먼저 잠가야, 발송 쪽이 상태를 바꾸는 중에
		// 리캡을 덮어쓰는 일이 없고, 막힐 때 쓸데없이 계산한 일도 없다.
		recapPublicationWriter.lockForRecalculation(targetMonth);
		// 같은 달을 다시 계산하면 이전 결과를 교체한다. p_recap에는 월이 맨 앞인 인덱스가 없어 삭제할 때마다 테이블 전체를
		// 읽으므로, 통계 항목마다 지우지 않고 그 달을 한 번에 지운다 (항목이 없어진 경우 남은 옛 행도 함께 정리된다)
		userRecapRepository.deleteByMonth(targetMonth);
		for (SummaryType summaryType : SummaryType.values()) {
			saveRecaps(summaryType, targetMonth, statsByUser);
		}
		// 저장된 리캡에서 사용자를 뽑으므로 리캡을 모두 저장한 뒤에 만든다
		recapPublicationWriter.replaceOutbox(targetMonth);
	}

	@Override
	@Transactional(readOnly = true)
	public List<Recap> getUserRecap(UUID requesterId, String requesterRole, UUID userId, String targetMonth) {
		validateReadable(requesterId, requesterRole, userId);
		String month = TargetMonth.validate(targetMonth);

		List<Recap> recaps = userRecapRepository.findByUserIdAndTargetMonth(userId, month);
		if (recaps.isEmpty()) {
			throw CustomBusinessException.from(UserRecapServiceCode.USER_RECAP_NOT_FOUND);
		}
		return recaps;
	}

	@Override
	@Transactional(readOnly = true)
	public List<String> getRecapMonths(UUID requesterId, String requesterRole, UUID userId) {
		validateReadable(requesterId, requesterRole, userId);
		return userRecapRepository.findTargetMonthsByUserId(userId);
	}

	/**
	 * 본인의 리캡이거나 MASTER만 읽을 수 있다.
	 * 게이트웨이를 거치지 않아 X-User-Id가 없으면 requesterId가 null인데, 이것은 어느 사용자와도 같지 않으므로 거절된다.
	 */
	private void validateReadable(UUID requesterId, String requesterRole, UUID userId) {
		boolean isMaster = requesterRole != null && MASTER_ROLE.equalsIgnoreCase(requesterRole.trim());
		boolean isOwner = requesterId != null && requesterId.equals(userId);
		if (!isMaster && !isOwner) {
			throw CustomBusinessException.from(CommonServiceCode.FORBIDDEN);
		}
	}

	private void saveRecaps(SummaryType summaryType, String targetMonth,
		Map<UUID, UserRunningStats> statsByUser) {

		Map<UUID, Double> valueByUser = statsByUser.entrySet().stream()
			.collect(Collectors.toMap(Map.Entry::getKey, e -> summaryType.valueOf(e.getValue())));

		double average = valueByUser.values().stream()
			.mapToDouble(Double::doubleValue)
			.average()
			.orElse(0);

		Map<Double, Double> percentiles = summaryType.percentiles(valueByUser.values());

		List<Recap> recaps = valueByUser.entrySet().stream()
			.map(e -> Recap.of(e.getKey(), targetMonth,
				SummaryDetail.of(summaryType, e.getValue(), average, percentiles.get(e.getValue()))))
			.toList();

		// 한 줄씩 INSERT하면 10만 건에 15초 넘게 걸리고 엔티티 10만 개가 메모리에 쌓인다. JDBC 배치로 나눠 저장한다
		// (같은 트랜잭션 안이므로 중간에 실패하면 삭제와 저장이 모두 롤백된다)
		recapBatchWriter.saveAllInBatches(recaps);
	}
}
