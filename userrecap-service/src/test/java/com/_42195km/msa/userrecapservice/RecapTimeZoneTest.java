package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;
import com._42195km.msa.userrecapservice.application.service.TargetMonth;
import com._42195km.msa.userrecapservice.infrastructure.job.scheduling.RecapJobScheduler;

/** 리캡이 "월"과 "어제"를 서울 기준으로 세는지 확인한다. 서버(JVM) 시간대가 달라도 결과가 같아야 한다. */
class RecapTimeZoneTest {

	@Test
	@DisplayName("Gradle 테스트 JVM은 Asia/Seoul이다 (루트 build.gradle이 정한다)")
	void testJvmRunsInSeoul() {
		assertThat(ZoneId.systemDefault()).isEqualTo(RecapTimeZone.SEOUL);
	}

	@Test
	@DisplayName("월의 범위는 서울 시각으로 1일 00:00 이상 ~ 다음 달 1일 00:00 미만이다")
	void monthRangeIsSeoulMidnight() {
		TargetMonth.Range range = TargetMonth.rangeOf(YearMonth.of(2026, 12));

		assertThat(range.start()).isEqualTo(LocalDateTime.of(2026, 12, 1, 0, 0));
		assertThat(range.end()).isEqualTo(LocalDateTime.of(2027, 1, 1, 0, 0));
	}

	@Test
	@DisplayName("서울 12월 1일 06:00에 만든 기록은 12월 범위에 들고 11월 범위에는 들지 않는다")
	void firstOfMonthMorningBelongsToThatMonth() {
		// 2026-11-30T21:00Z == 2026-12-01T06:00 KST. 서버가 UTC였다면 이 기록은 11월로 묶였을 시각이다
		Instant instant = Instant.parse("2026-11-30T21:00:00Z");
		LocalDateTime createdAt = LocalDateTime.ofInstant(instant, RecapTimeZone.SEOUL);
		assertThat(createdAt).isEqualTo(LocalDateTime.of(2026, 12, 1, 6, 0));

		TargetMonth.Range december = TargetMonth.rangeOf(YearMonth.of(2026, 12));
		TargetMonth.Range november = TargetMonth.rangeOf(YearMonth.of(2026, 11));

		assertThat(!createdAt.isBefore(december.start()) && createdAt.isBefore(december.end())).isTrue();
		assertThat(!createdAt.isBefore(november.start()) && createdAt.isBefore(november.end())).isFalse();
	}

	@Test
	@DisplayName("스케줄러는 서울 기준 어제가 속한 달을 대상으로 한다 (UTC 날짜로 세면 하루 어긋나는 시각)")
	void schedulerCountsYesterdayInSeoul() {
		// 서울 2026-12-02 00:30 == UTC 2026-12-01 15:30. UTC로 세면 어제는 11-30(11월), 서울로 세면 12-01(12월)이다
		Instant now = Instant.parse("2026-12-01T15:30:00Z");

		assertThat(RecapJobScheduler.targetMonthOf(Clock.fixed(now, RecapTimeZone.SEOUL))).isEqualTo("2026-12");
		assertThat(RecapJobScheduler.targetMonthOf(Clock.fixed(now, ZoneOffset.UTC))).isEqualTo("2026-11");
	}

	@Test
	@DisplayName("자정 직후(서울 12-01 00:00)에는 지난달을 확정한다")
	void schedulerAtMidnightFinalizesPreviousMonth() {
		Instant midnightSeoul = Instant.parse("2026-11-30T15:00:00Z");

		assertThat(RecapJobScheduler.targetMonthOf(Clock.fixed(midnightSeoul, RecapTimeZone.SEOUL))).isEqualTo("2026-11");
	}

	@Test
	@DisplayName("서버 시각은 서울 오프셋(+09:00)을 붙여 내보낸다")
	void serverTimeGetsSeoulOffset() {
		LocalDateTime serverTime = LocalDateTime.of(2026, 12, 12, 0, 36, 49, 263_000_000);

		assertThat(RecapTimeZone.toSeoulOffset(serverTime).toString()).isEqualTo("2026-12-12T00:36:49.263+09:00");
		assertThat(RecapTimeZone.toSeoulOffset(null)).isNull();
	}
}
