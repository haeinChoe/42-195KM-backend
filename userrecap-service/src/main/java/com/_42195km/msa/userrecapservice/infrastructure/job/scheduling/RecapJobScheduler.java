package com._42195km.msa.userrecapservice.infrastructure.job.scheduling;

import java.time.LocalDate;
import java.time.YearMonth;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class RecapJobScheduler {
	private final JobLauncher jobLauncher;
	private final Job recapJob;

	@Scheduled(cron = "${recap.schedule.cron:0 0 0 * * *}")
	public void runRecapJob() {
		// 어제가 속한 달을 계산한다. 그래야 매월 1일에 지난달 말일까지 반영된 최종 결과가 만들어진다.
		String targetMonth = YearMonth.from(LocalDate.now().minusDays(1)).toString();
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

}
