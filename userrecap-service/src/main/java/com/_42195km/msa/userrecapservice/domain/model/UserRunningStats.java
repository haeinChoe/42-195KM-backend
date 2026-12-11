package com._42195km.msa.userrecapservice.domain.model;

/** 한 사용자의 한 달 러닝 기록 합계. 기록 원본 대신 이 값만 메모리에 보관한다. */
public record UserRunningStats(
	double totalDistance,
	double totalPace,
	long recordCount
) {
	public static UserRunningStats of(double distance, double pace) {
		return new UserRunningStats(distance, pace, 1);
	}

	public UserRunningStats merge(UserRunningStats other) {
		return new UserRunningStats(
			totalDistance + other.totalDistance,
			totalPace + other.totalPace,
			recordCount + other.recordCount
		);
	}

	public double averagePace() {
		return totalPace / recordCount;
	}
}
