package com._42195km.msa.userrecapservice.infrastructure.job.recovery;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.infrastructure.job.config.PeriodicRecapJobConfig;
import com._42195km.msa.userrecapservice.infrastructure.job.config.RecapDeliveryJobConfig;
import com._42195km.msa.userrecapservice.infrastructure.job.config.RecapFileJobConfig;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 서버가 배치 도중 죽어서 STARTED(또는 STARTING, STOPPING)로 남은 recapJob, recapFileJob 실행을 시작할 때 FAILED로 바꾼다.
 *
 * <p>왜 필요한가: 프로세스가 kill -9나 장애로 죽으면 JobRepository는 그 사실을 알 방법이 없어서 실행 기록이 계속 STARTED로 남는다.
 * 그러면 BatchRecapJobService.start()의 "실행 중인지 확인"이 그 달을 영원히 409로 막는다.
 * Spring Batch 레퍼런스(Advanced Meta-Data Usage > Aborting a Job)도 "프로세스가 죽었다면 JobRepository에 직접 알려 줘야 하고
 * (FAILED 또는 ABANDONED로 상태 변경), 자동화할 방법이 없다"고 한다. 그 "알려 주는" 일을 이 클래스가 맡는다.
 * 메타 테이블에 SQL을 쓰지 않고 JobExplorer(읽기)와 JobRepository(갱신) 공식 API만 쓴다.</p>
 *
 * <p>전제: 서버는 1대이고, 새로 뜬 서버가 시작하는 시점에 이전 서버가 돌리던 배치는 이미 죽었다고 본다.
 * ECS 롤링 배포는 이 전제가 잠깐 깨질 수 있다(기본 설정에서는 새 태스크가 먼저 뜨고, 옛 태스크는 종료 유예 시간 동안 살아 있다).
 * 그래서 살아 있는 실행을 잘못 FAILED로 바꾸지 않도록 갱신은 낙관적 락에 맡긴다: 돌고 있는 step은 tasklet 호출(묶음)마다 version이 올라가
 * 이 클래스의 갱신이 충돌로 실패하고, 그 실행은 건드리지 않은 채 경고만 남기고 건너뛴다(step을 먼저, 실행을 나중에 갱신한다).
 * 이 보호가 닿지 않는 틈(묶음 사이가 아닌 조용한 구간, 시작 대기 중인 STARTING)은 남아 있다. 근본 해결은 겹쳐 뜨지 않게
 * 배포 설정(deployment_maximum_percent=100, deployment_minimum_healthy_percent=0)을 바꾸는 것이다.
 * FAILED로 바꾸는 것은 안전하다: 실행마다 time 파라미터가 달라 새 JobInstance가 되므로 이 실행을 재시작할 일이 없고,
 * recapJob은 집계가 메모리에만 있어서 재시작해도 쓸 수 없는 상태이기 때문이다.</p>
 *
 * <p>recapFileJob도 같은 이유로 필요하다. 이 잡은 파티션을 쓰므로 죽은 서버에는 매니저 step과 워커 step 실행이 모두 STARTED로 남는다
 * (아래 markFailed가 실행에 속한 실행 중인 step을 모두 바꾼다). 이 잡을 다시 돌리는 것은 안전하다: 올린 행은 outbox에 표시돼 있고
 * 표시되지 않은 행만 같은 키에 덮어써 올리므로, FAILED로 정리한 뒤 새로 시작하면 빠진 것만 이어서 처리한다.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaleRecapJobCleaner {

	/** 정리할 잡 이름들. 새 잡을 추가하면 여기에 넣는다 */
	private static final List<String> JOB_NAMES = List.of(
		PeriodicRecapJobConfig.JOB_NAME,
		RecapFileJobConfig.JOB_NAME,
		RecapDeliveryJobConfig.JOB_NAME
	);

	private final JobExplorer jobExplorer;
	private final JobRepository jobRepository;

	/** 애플리케이션이 뜬 직후에 한 번 정리한다. 정리가 실패해도 서버 기동을 막지 않는다 */
	@EventListener(ApplicationReadyEvent.class)
	public void cleanUpOnStartup() {
		try {
			cleanUp();
		} catch (RuntimeException e) {
			log.error("죽은 리캡 작업 실행을 정리하지 못했습니다", e);
		}
	}

	/**
	 * 지금 "실행 중"으로 기록된 recapJob, recapFileJob 실행을 모두 FAILED로 바꾸고 정리한 실행 ID를 돌려준다.
	 * 호출하는 시점에 이 프로세스가 돌리는 작업이 없어야 한다(시작 직후에만 부른다).
	 */
	public List<Long> cleanUp() {
		List<Long> cleaned = new ArrayList<>();
		for (String jobName : JOB_NAMES) {
			for (JobExecution execution : jobExplorer.findRunningJobExecutions(jobName)) {
				try {
					markFailed(execution);
					cleaned.add(execution.getId());
				} catch (RuntimeException e) {
					// 예: 다른 곳에서 동시에 갱신해 낙관적 락 충돌이 난 경우. 나머지 실행은 계속 정리한다
					log.warn("{} 실행을 정리하지 못해 건너뜁니다: jobExecutionId={}", jobName, execution.getId(), e);
				}
			}
		}
		if (!cleaned.isEmpty()) {
			log.warn("서버가 비정상 종료돼 실행 중으로 남은 리캡 작업 {}건을 FAILED로 정리했습니다: jobExecutionIds={}",
				cleaned.size(), cleaned);
		}
		return cleaned;
	}

	private void markFailed(JobExecution execution) {
		LocalDateTime now = LocalDateTime.now();
		// exitDescription의 첫 줄은 상태 조회 API의 failureMessages로 그대로 나간다. 원인을 알 수 있게 쓴다
		String reason = "서버가 비정상 종료돼 실행이 끝나지 못한 것으로 보고, 서버 시작 시 FAILED로 정리했습니다 "
			+ "(정리 전 상태: " + execution.getStatus() + ", 마지막 갱신: " + execution.getLastUpdated() + ")";

		for (StepExecution step : execution.getStepExecutions()) {
			if (step.getStatus().isRunning()) {
				step.setStatus(BatchStatus.FAILED);
				step.setExitStatus(ExitStatus.FAILED.addExitDescription(reason));
				step.setEndTime(now);
				jobRepository.update(step);
			}
		}
		execution.setStatus(BatchStatus.FAILED);
		execution.setExitStatus(ExitStatus.FAILED.addExitDescription(reason));
		execution.setEndTime(now);
		jobRepository.update(execution);
		log.info("{} 실행을 FAILED로 정리: jobExecutionId={}, targetMonth={}",
			execution.getJobInstance().getJobName(), execution.getId(), execution.getJobParameters().getString("targetMonth"));
	}
}
