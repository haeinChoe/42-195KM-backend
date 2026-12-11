package com._42195km.msa.userrecapservice.infrastructure.job.scheduling;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class RecapJobScheduler {
	private final JobLauncher jobLauncher;
	private final Job recapJob;

	/** 서버 시간대와 관계없이 "오늘"과 cron의 "자정"을 서울 기준으로 센다 */
	private final Clock clock = Clock.system(RecapTimeZone.SEOUL);

	@Scheduled(cron = "${recap.schedule.cron:0 0 0 * * *}", zone = RecapTimeZone.SEOUL_ID)
	public void runRecapJob() {
		String targetMonth = targetMonthOf(clock);
		JobParameters jobParameters = new JobParametersBuilder()
			.addString("targetMonth", targetMonth)
			.addLong("time", System.currentTimeMillis())
			.toJobParameters();
		try {
			JobExecution execution = jobLauncher.run(recapJob, jobParameters);
			log.info("recapJob 종료: targetMonth={}, status={}", targetMonth, execution.getStatus());
		} catch (Exception e) {
			log.error("recapJob 실행 실패: targetMonth={}", targetMonth, e);
		}
	}

	/**
	 * 어제가 속한 달을 계산한다. 그래야 매월 1일에 지난달 말일까지 반영된 최종 결과가 만들어진다.
	 * 날짜는 clock의 시간대(운영에서는 서울)로 센다.
	 */
	public static String targetMonthOf(Clock clock) {
		return YearMonth.from(LocalDate.now(clock).minusDays(1)).toString();
	}

}
