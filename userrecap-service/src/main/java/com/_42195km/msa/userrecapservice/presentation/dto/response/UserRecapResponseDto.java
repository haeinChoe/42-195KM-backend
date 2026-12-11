package com._42195km.msa.userrecapservice.presentation.dto.response;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;
import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;

import lombok.extern.slf4j.Slf4j;

/** 한 사용자의 한 달 리캡. p_recap의 행(통계 항목 하나)이 summaries의 항목 하나가 된다. calculatedAt은 서울 오프셋(+09:00)이 붙는다. */
public record UserRecapResponseDto(
	UUID userId,
	String targetMonth,
	OffsetDateTime calculatedAt,
	List<RecapSummaryResponseDto> summaries
) {

	public static UserRecapResponseDto from(UUID userId, String targetMonth, List<Recap> recaps) {
		// 모르는 이름의 행(항목 이름이 바뀐 뒤 남은 예전 결과)은 type을 정할 수 없어 뺀다
		List<RecapSummaryResponseDto> summaries = recaps.stream()
			.map(RecapSummaryResponseDto::from)
			.filter(Objects::nonNull)
			.sorted(Comparator.comparing(RecapSummaryResponseDto::type))
			.toList();
		// 한 번의 실행이 모든 행을 한 트랜잭션으로 넣으므로, 가장 늦은 생성 시각이 그 실행의 시각이다
		LocalDateTime calculatedAt = recaps.stream()
			.map(Recap::getCreatedAt)
			.max(Comparator.naturalOrder())
			.orElseThrow();
		return new UserRecapResponseDto(userId, targetMonth, RecapTimeZone.toSeoulOffset(calculatedAt), summaries);
	}

	@Slf4j
	public record RecapSummaryResponseDto(
		SummaryType type,
		String name,
		double statistics,
		double averageStatistics,
		double userPercentile
	) {
		static RecapSummaryResponseDto from(Recap recap) {
			var detail = recap.getRecapDetail();
			return SummaryType.fromName(detail.getName())
				.map(type -> new RecapSummaryResponseDto(type, detail.getName(), detail.getStatistics(),
					detail.getAverageStatistics(), detail.getUserPercentile()))
				.orElseGet(() -> {
					log.warn("알 수 없는 리캡 항목 이름을 건너뜁니다: {}", detail.getName());
					return null;
				});
		}
	}
}
