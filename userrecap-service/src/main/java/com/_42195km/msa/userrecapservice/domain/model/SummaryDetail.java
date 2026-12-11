package com._42195km.msa.userrecapservice.domain.model;

import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@NoArgsConstructor
@EqualsAndHashCode
public class SummaryDetail {

	@Column(name = "name", nullable = false)
	private String name;

	/** 이 사용자의 값 */
	@Column(name = "statistics", nullable = false)
	private Double statistics;

	/** 전체 사용자의 평균 (비교용) */
	@Column(name = "average_statistics", nullable = false)
	private Double averageStatistics;

	@Column(name = "user_percentile", nullable = false)
	private Double userPercentile;

	private SummaryDetail(String name, Double statistics, Double averageStatistics, Double userPercentile) {
		validateName(name);

		this.name = name;
		this.statistics = statistics;
		this.averageStatistics = averageStatistics;
		this.userPercentile = userPercentile;
	}

	public static SummaryDetail of(SummaryType summaryType, Double statistics, Double averageStatistics,
		Double userPercentile) {
		return new SummaryDetail(
			summaryType.getName(),
			statistics,
			averageStatistics,
			userPercentile
		);
	}

	private void validateName(String name) {
		if (name.isBlank()) {
			throw new IllegalArgumentException("요약 정보 제목은 비워둘 수 없습니다.");
		}
	}
}
