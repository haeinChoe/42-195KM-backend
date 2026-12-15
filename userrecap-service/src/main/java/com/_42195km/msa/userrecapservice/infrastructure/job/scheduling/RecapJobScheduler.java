package com._42195km.msa.userrecapservice.infrastructure.job.scheduling;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@ConditionalOnProperty(name = "recap.schedule.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class RecapJobScheduler {
	/**
	 * 실행 API와 같은 시작 경로(RecapJobService.start)를 쓴다. 이전에는 JobLauncher를 직접 불러서 "같은 월이 실행 중인지"
	 * 확인을 거치지 않았고, 수동으로 돌고 있는 달을 자정 배치가 동시에 또 계산할 수 있었다.
	 */
	private final RecapJobService recapJobService;

	/** 서버 시간대와 관계없이 "오늘"과 cron의 "자정"을 서울 기준으로 센다 */
	private final Clock clock = Clock.system(RecapTimeZone.SEOUL);

	@Scheduled(cron = "${recap.schedule.cron:0 0 0 * * *}", zone = RecapTimeZone.SEOUL_ID)
	public void runRecapJob() {
		String targetMonth = targetMonthOf(clock);
		try {
			RecapJobExecutionInfo execution = recapJobService.start(targetMonth);
			if ("FAILED".equals(execution.status())) {
				// 스레드 풀 대기열이 가득 차면 시작하자마자 FAILED로 기록된 실행이 돌아온다
				log.error("recapJob을 시작하지 못했습니다: targetMonth={}, jobExecutionId={}, exitDescription={}",
					targetMonth, execution.jobExecutionId(), execution.exitDescription());
				return;
			}
			// 작업은 스레드 풀에서 비동기로 돈다. 끝나는 시점의 로그는 잡의 listener가 남긴다
			log.info("recapJob 시작 요청: targetMonth={}, jobExecutionId={}", targetMonth, execution.jobExecutionId());
		} catch (CustomBusinessException e) {
			if (e.getCode() == UserRecapServiceCode.RECAP_JOB_ALREADY_RUNNING) {
				// 수동 실행 등으로 같은 달이 이미 돌고 있다. 겹쳐 돌리지 않고 이번 자정 실행은 건너뛴다
				log.warn("recapJob이 이미 실행 중이라 이번 예약 실행을 건너뜁니다: targetMonth={}", targetMonth);
			} else if (e.getCode() == UserRecapServiceCode.RECAP_ALREADY_DELIVERED) {
				// 그 달의 메일 발송이 이미 시작됐다. 다시 계산하면 받은 메일과 달라지므로 이번 자정 실행은 건너뛴다
				log.warn("해당 월은 이미 발송이 시작되어 이번 예약 실행을 건너뜁니다: targetMonth={}", targetMonth);
			} else {
				log.error("recapJob 실행 실패: targetMonth={}", targetMonth, e);
			}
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
