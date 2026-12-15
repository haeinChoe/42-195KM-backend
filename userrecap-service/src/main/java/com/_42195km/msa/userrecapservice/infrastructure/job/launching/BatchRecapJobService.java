package com._42195km.msa.userrecapservice.infrastructure.job.launching;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobExecutionException;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.launch.support.TaskExecutorJobLauncher;
import org.springframework.batch.core.repository.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;
import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo.StepInfo;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.RecapDeliveryJobGuard;
import com._42195km.msa.userrecapservice.application.service.RecapFileJobGuard;
import com._42195km.msa.userrecapservice.application.service.RecapJobService;
import com._42195km.msa.userrecapservice.application.service.TargetMonth;
import com._42195km.msa.userrecapservice.domain.model.PublicationStatus;
import com._42195km.msa.userrecapservice.domain.model.RecapPublication;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationRepository;
import com._42195km.msa.userrecapservice.infrastructure.job.config.PeriodicRecapJobConfig;
import com._42195km.msa.userrecapservice.infrastructure.job.config.RecapDeliveryJobConfig;
import com._42195km.msa.userrecapservice.infrastructure.job.config.RecapFileJobConfig;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * recapJob을 API 요청에서 시작한다.
 *
 * <p>Spring Boot가 만드는 기본 JobLauncher는 호출한 스레드에서 작업을 끝까지 실행하므로 요청이 작업이 끝날 때까지 막힌다.
 * 그래서 이 클래스가 전용 스레드 풀을 쓰는 TaskExecutorJobLauncher를 따로 가진다. 리캡 계산 잡(recapJob)과 파일 잡(recapFileJob)이
 * 같은 launcher, 같은 락을 쓴다. 그래야 "같은 달의 계산이 도는 중에 파일 작업을 시작하는" 요청도 같은 확인으로 막을 수 있다.
 * 이 launcher와 풀은 빈으로 등록하지 않는다. 등록하면 기본 JobLauncher와 타입이 겹쳐 스케줄러의 주입이 모호해지고,
 * Executor 빈이 생기면 Spring Boot의 기본 applicationTaskExecutor도 사라지기 때문이다.
 * 스케줄러(RecapJobScheduler)도 JobLauncher를 직접 쓰지 않고 이 서비스의 start()로 시작한다. 그래야 수동 실행과 예약 실행이
 * 같은 락, 같은 "실행 중" 확인을 거친다.</p>
 */
@Slf4j
@Service
public class BatchRecapJobService implements RecapJobService {

	private static final String JOB_NAME = PeriodicRecapJobConfig.JOB_NAME;
	private static final String FILE_JOB_NAME = RecapFileJobConfig.JOB_NAME;
	private static final String DELIVERY_JOB_NAME = RecapDeliveryJobConfig.JOB_NAME;
	private static final String TARGET_MONTH = "targetMonth";

	private final Job recapJob;
	private final Job recapFileJob;
	private final Job recapDeliveryJob;
	private final JobExplorer jobExplorer;
	private final ThreadPoolTaskExecutor executor;
	private final JobLauncher asyncJobLauncher;
	private final RecapPublicationRepository publicationRepository;

	public BatchRecapJobService(@Qualifier("recapJob") Job recapJob, @Qualifier("recapFileJob") Job recapFileJob,
		@Qualifier("recapDeliveryJob") Job recapDeliveryJob,
		JobRepository jobRepository, JobExplorer jobExplorer, RecapPublicationRepository publicationRepository)
		throws Exception {
		this.recapJob = recapJob;
		this.recapFileJob = recapFileJob;
		this.recapDeliveryJob = recapDeliveryJob;
		this.jobExplorer = jobExplorer;
		this.publicationRepository = publicationRepository;

		// 월간 작업은 드물고 무거우므로 동시에 2개까지만 돌린다. 넘치면 대기열(STARTING)에서 순서를 기다린다.
		this.executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("recap-job-");
		executor.setCorePoolSize(2);
		executor.setMaxPoolSize(2);
		executor.setQueueCapacity(10);
		// 종료할 때 돌고 있는 작업이 끝나기를 잠시 기다린다
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds(30);
		executor.initialize();

		TaskExecutorJobLauncher launcher = new TaskExecutorJobLauncher();
		launcher.setJobRepository(jobRepository);
		launcher.setTaskExecutor(executor);
		launcher.afterPropertiesSet();
		this.asyncJobLauncher = launcher;
	}

	@PreDestroy
	void shutdown() {
		executor.shutdown();
	}

	/**
	 * "실행 중인지 확인 -> 시작"을 한 덩어리로 묶어, 같은 인스턴스에서 동시에 온 같은 월 요청이 둘 다 통과하지 못하게 한다.
	 * launcher.run()은 실행 기록(STARTING)을 DB에 저장한 뒤에 돌아오므로, 락을 놓은 직후의 다음 확인에 그 실행이 보인다.
	 * 인스턴스가 여러 개이면 서로의 락은 보이지 않아 아주 드물게 둘 다 통과할 수 있다(DB 기록은 서로 보인다).
	 */
	@Override
	public synchronized RecapJobExecutionInfo start(String targetMonth) {
		String month = TargetMonth.validate(targetMonth);
		if (isRunning(JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_JOB_ALREADY_RUNNING);
		}
		if (isRunning(DELIVERY_JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_DELIVERY_JOB_ALREADY_RUNNING);
		}
		// 발송이 시작된 달을 다시 계산하면 사용자가 받은 메일과 저장된 리캡이 달라지므로 작업을 만들기 전에 거절한다.
		// 이 확인은 잠그지 않고 읽기만 하므로 바로 뒤에 상태가 바뀔 수 있다. 그 경우는 저장 단계가 행을 잠그고 다시 막는다
		if (isDeliveryStarted(month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_ALREADY_DELIVERED);
		}

		JobExecution execution = launch(recapJob, parameters(month, null), UserRecapServiceCode.RECAP_JOB_ALREADY_RUNNING);
		return get(execution.getId());
	}

	/**
	 * 파일 작업도 계산 작업과 같은 락 안에서 확인하고 시작한다. 확인 순서: 같은 달의 파일 작업이 도는 중 -> 같은 달의 계산이 도는 중 ->
	 * 발행 상태. 계산이 도는 중이면 발행이 아직 없거나 곧 바뀔 것이므로 상태보다 먼저 알려야 원인이 맞는다.
	 * 발행 상태 확인은 잠그지 않고 읽기만 한다. 바로 뒤에 상태가 바뀌는 경우는 작업의 첫 단계와 마지막 단계(잠그고 확인)가 다시 막는다.
	 */
	@Override
	public synchronized RecapJobExecutionInfo startFileJob(String targetMonth) {
		String month = TargetMonth.validate(targetMonth);
		if (isRunning(FILE_JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_FILE_JOB_ALREADY_RUNNING);
		}
		if (isRunning(DELIVERY_JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_DELIVERY_JOB_ALREADY_RUNNING);
		}
		if (isRunning(JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_JOB_ALREADY_RUNNING);
		}
		RecapFileJobGuard.requireBuildable(publicationRepository.findByTargetMonth(month));

		JobExecution execution = launch(recapFileJob, parameters(month, null),
			UserRecapServiceCode.RECAP_FILE_JOB_ALREADY_RUNNING);
		return get(execution.getId());
	}

	@Override
	public synchronized RecapJobExecutionInfo startDeliveryJob(String targetMonth, boolean retryFailed) {
		String month = TargetMonth.validate(targetMonth);
		if (isRunning(DELIVERY_JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_DELIVERY_JOB_ALREADY_RUNNING);
		}
		if (isRunning(FILE_JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_FILE_JOB_ALREADY_RUNNING);
		}
		if (isRunning(JOB_NAME, month)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_JOB_ALREADY_RUNNING);
		}
		RecapDeliveryJobGuard.requireDeliverable(publicationRepository.findByTargetMonth(month));

		JobExecution execution = launch(recapDeliveryJob, parameters(month, retryFailed),
			UserRecapServiceCode.RECAP_DELIVERY_JOB_ALREADY_RUNNING);
		return get(execution.getId());
	}

	private JobParameters parameters(String month, Boolean retryFailed) {
		JobParametersBuilder builder = new JobParametersBuilder()
			.addString(TARGET_MONTH, month)
			.addLong("time", System.currentTimeMillis());
		if (retryFailed != null) {
			builder.addString("retryFailed", Boolean.toString(retryFailed));
		}
		return builder.toJobParameters();
	}

	private JobExecution launch(Job job, JobParameters parameters, UserRecapServiceCode alreadyRunning) {
		String month = parameters.getString(TARGET_MONTH);
		JobExecution execution;
		try {
			// 실행 정보만 만들어 저장하고 바로 돌아온다. 실제 작업은 스레드 풀에서 돈다
			execution = asyncJobLauncher.run(job, parameters);
		} catch (JobExecutionAlreadyRunningException e) {
			throw CustomBusinessException.from(alreadyRunning);
		} catch (JobExecutionException e) {
			throw new IllegalStateException(job.getName() + " 작업을 시작하지 못했습니다: " + month, e);
		}
		log.info("{} 시작 요청: targetMonth={}, jobExecutionId={}", job.getName(), month, execution.getId());
		return execution;
	}

	/**
	 * 같은 월의 실행이 있는지 DB 기록으로 확인한다. 스케줄러나 다른 인스턴스가 시작한 실행도 보인다.
	 * Spring Batch 5.2의 findRunningJobExecutions는 상태가 STARTING, STARTED, STOPPING인 실행을 돌려주므로,
	 * 스레드 풀 대기열에서 아직 시작하지 못한 실행(STARTING)도 "실행 중"으로 센다.
	 */
	private boolean isRunning(String jobName, String month) {
		return jobExplorer.findRunningJobExecutions(jobName).stream()
			.anyMatch(e -> month.equals(e.getJobParameters().getString(TARGET_MONTH)));
	}

	private boolean isDeliveryStarted(String month) {
		return publicationRepository.findByTargetMonth(month)
			.map(RecapPublication::getStatus)
			.map(PublicationStatus::isDeliveryStarted)
			.orElse(false);
	}

	@Override
	public RecapJobExecutionInfo get(long jobExecutionId) {
		// JobExplorer는 DB에서 읽은 시점의 사본을 돌려주므로 돌고 있는 작업과 동시에 읽어도 안전하다
		JobExecution execution = jobExplorer.getJobExecution(jobExecutionId);
		if (execution == null || !isRecapJob(execution.getJobInstance().getJobName())) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_JOB_EXECUTION_NOT_FOUND);
		}
		return toInfo(execution);
	}

	private static boolean isRecapJob(String jobName) {
		return JOB_NAME.equals(jobName) || FILE_JOB_NAME.equals(jobName) || DELIVERY_JOB_NAME.equals(jobName);
	}

	private RecapJobExecutionInfo toInfo(JobExecution execution) {
		List<StepExecution> stepExecutions = new ArrayList<>(execution.getStepExecutions());
		stepExecutions.sort(Comparator.comparing(StepExecution::getId, Comparator.nullsLast(Comparator.naturalOrder())));
		List<StepInfo> steps = stepExecutions.stream().map(BatchRecapJobService::toInfo).toList();

		return new RecapJobExecutionInfo(
			execution.getId(),
			execution.getJobInstance().getInstanceId(),
			execution.getJobInstance().getJobName(),
			execution.getJobParameters().getString(TARGET_MONTH),
			execution.getStatus().name(),
			execution.getExitStatus().getExitCode(),
			execution.getExitStatus().getExitDescription(),
			execution.getCreateTime(),
			execution.getStartTime(),
			execution.getEndTime(),
			execution.getLastUpdated(),
			failureMessages(execution),
			steps
		);
	}

	private static StepInfo toInfo(StepExecution step) {
		return new StepInfo(
			step.getStepName(),
			step.getStatus().name(),
			step.getExitStatus().getExitCode(),
			step.getExitStatus().getExitDescription(),
			step.getReadCount(),
			step.getWriteCount(),
			step.getCommitCount(),
			step.getRollbackCount(),
			step.getReadSkipCount(),
			step.getWriteSkipCount(),
			step.getProcessSkipCount(),
			step.getFilterCount(),
			step.getStartTime(),
			step.getEndTime()
		);
	}

	/**
	 * 실패 원인 메시지. 예외 객체는 메모리에만 있고 DB에는 저장되지 않으므로(JobExplorer가 읽은 사본에는 없다),
	 * 저장된 exitDescription(예외 이름과 메시지로 시작하는 스택 트레이스)의 첫 줄을 대신 쓴다.
	 */
	private static List<String> failureMessages(JobExecution execution) {
		List<String> messages = execution.getAllFailureExceptions().stream()
			.map(Throwable::getMessage)
			.filter(Objects::nonNull)
			.toList();
		if (!messages.isEmpty() || execution.getStatus() != BatchStatus.FAILED) {
			return messages;
		}
		List<String> descriptions = new ArrayList<>();
		descriptions.add(execution.getExitStatus().getExitDescription());
		execution.getStepExecutions().stream()
			.filter(s -> s.getStatus() == BatchStatus.FAILED)
			.forEach(s -> descriptions.add(s.getExitStatus().getExitDescription()));
		return descriptions.stream()
			.filter(Objects::nonNull)
			.map(d -> d.lines().findFirst().orElse(""))
			.filter(line -> !line.isBlank())
			.distinct()
			.toList();
	}
}
