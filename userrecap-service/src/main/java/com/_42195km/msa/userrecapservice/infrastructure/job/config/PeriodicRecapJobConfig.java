package com._42195km.msa.userrecapservice.infrastructure.job.config;

import java.util.Arrays;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobExecutionListener;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.FlowBuilder;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.flow.Flow;
import org.springframework.batch.core.job.flow.support.SimpleFlow;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.ItemReader;
import org.springframework.batch.item.ItemWriter;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.service.UserRecapService;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RunningRecordApiReader;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RunningStatsStore;

/**
 * 월간 리캡 잡: 러닝 기록 조회(chunk) → 통계 항목별 계산(병렬)
 * JobRepository 등 배치 기반 빈은 Spring Boot 자동 설정을 사용한다.
 */
@Configuration
public class PeriodicRecapJobConfig {

	private static final int CHUNK_SIZE = 500;

	@Bean
	public Job recapJob(JobRepository jobRepository, Step apiCallStep, Flow recapParallelFlowStep,
		RunningStatsStore statsStore) {
		Flow apiCallFlowStep = new FlowBuilder<SimpleFlow>("flowApiCallStep")
			.start(apiCallStep)
			.build();

		return new JobBuilder("recapJob", jobRepository)
			.listener(new JobExecutionListener() {
				@Override
				public void afterJob(JobExecution jobExecution) {
					// 성공하든 실패하든 메모리에 모아 둔 데이터를 비운다
					statsStore.clear(jobExecution.getId());
				}
			})
			.start(apiCallFlowStep)
			.on("COMPLETED")
			.to(recapParallelFlowStep)
			.end()
			.build();
	}

	@Bean
	public Step apiCallStep(
		JobRepository jobRepository,
		PlatformTransactionManager transactionManager,
		ItemReader<GetRunningRecordAppResponseDto> runningRecordItemReader,
		ItemWriter<GetRunningRecordAppResponseDto> runningRecordItemWriter
	) {
		return new StepBuilder("apiCallStep", jobRepository)
			.<GetRunningRecordAppResponseDto, GetRunningRecordAppResponseDto>chunk(CHUNK_SIZE, transactionManager)
			.reader(runningRecordItemReader)
			.writer(runningRecordItemWriter)
			// 조회 결과는 메모리에만 있으므로, 실패한 잡을 재시작하면 이 스텝도 다시 실행해야 한다
			.allowStartIfComplete(true)
			.build();
	}

	@Bean
	@StepScope
	public RunningRecordApiReader runningRecordItemReader(
		@Value("#{jobParameters['targetMonth']}") String targetMonth,
		RunningRecordClient client) {
		return new RunningRecordApiReader(targetMonth, client, CHUNK_SIZE);
	}

	@Bean
	@StepScope
	public ItemWriter<GetRunningRecordAppResponseDto> runningRecordItemWriter(
		@Value("#{stepExecution.jobExecutionId}") Long jobExecutionId,
		RunningStatsStore statsStore
	) {
		return chunk -> chunk.forEach(record -> statsStore.add(jobExecutionId, record));
	}

	@Bean
	public Flow recapParallelFlowStep(
		JobRepository jobRepository,
		PlatformTransactionManager transactionManager,
		UserRecapService userRecapService,
		RunningStatsStore statsStore,
		@Qualifier("recapTaskExecutor") TaskExecutor recapTaskExecutor
	) {
		Flow[] summaryFlows = Arrays.stream(SummaryType.values())
			.map(summaryType -> {
				Step step = new StepBuilder(summaryType.getName() + "_summaryStep", jobRepository)
					.tasklet((contribution, chunkContext) -> {
						StepExecution stepExecution = chunkContext.getStepContext().getStepExecution();
						userRecapService.createUserRecap(
							summaryType,
							stepExecution.getJobParameters().getString("targetMonth"),
							statsStore.get(stepExecution.getJobExecutionId()));
						return RepeatStatus.FINISHED;
					}, transactionManager)
					.build();
				return new FlowBuilder<Flow>(step.getName()).from(step).end();
			})
			.toArray(Flow[]::new);

		return new FlowBuilder<SimpleFlow>("recapParallelFlowStep")
			.split(recapTaskExecutor)
			.add(summaryFlows)
			.build();
	}

	@Bean(name = "recapTaskExecutor")
	public TaskExecutor taskExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(SummaryType.values().length);
		executor.setMaxPoolSize(SummaryType.values().length);
		executor.setThreadNamePrefix("recap-job-thread-");
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.initialize();
		return executor;
	}
}
