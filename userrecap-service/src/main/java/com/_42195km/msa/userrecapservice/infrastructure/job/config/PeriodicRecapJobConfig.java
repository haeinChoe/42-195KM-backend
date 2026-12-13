package com._42195km.msa.userrecapservice.infrastructure.job.config;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobExecutionListener;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.ItemReader;
import org.springframework.batch.item.ItemWriter;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.service.UserRecapService;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RunningRecordApiReader;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RunningStatsStore;

import lombok.extern.slf4j.Slf4j;

/**
 * 월간 리캡 잡: 러닝 기록 조회(chunk) → 통계 계산·저장(한 트랜잭션)
 * JobRepository 등 배치 기반 빈은 Spring Boot 자동 설정을 사용한다.
 */
@Configuration
@Slf4j
public class PeriodicRecapJobConfig {

	/** 잡 이름. 실행 중 확인, 죽은 실행 정리가 이 이름으로 실행 기록을 찾는다 */
	public static final String JOB_NAME = "recapJob";

	private static final int CHUNK_SIZE = 500;

	@Bean
	public Job recapJob(JobRepository jobRepository, Step apiCallStep, Step recapSaveStep,
		RunningStatsStore statsStore) {
		return new JobBuilder(JOB_NAME, jobRepository)
			.listener(new JobExecutionListener() {
				@Override
				public void afterJob(JobExecution jobExecution) {
					// 스케줄러도 비동기로 시작하게 되면서 호출한 쪽에서 종료 결과를 볼 수 없다. 끝나는 시점에 여기서 남긴다
					log.info("recapJob 종료: targetMonth={}, jobExecutionId={}, status={}",
						jobExecution.getJobParameters().getString("targetMonth"), jobExecution.getId(),
						jobExecution.getStatus());
					// 성공하든 실패하든 메모리에 모아 둔 데이터를 비운다
					statsStore.clear(jobExecution.getId());
				}
			})
			.start(apiCallStep)
			.next(recapSaveStep)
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
	public Step recapSaveStep(
		JobRepository jobRepository,
		PlatformTransactionManager transactionManager,
		UserRecapService userRecapService,
		RunningStatsStore statsStore
	) {
		return new StepBuilder("recapSaveStep", jobRepository)
			.tasklet((contribution, chunkContext) -> {
				StepExecution stepExecution = chunkContext.getStepContext().getStepExecution();
				userRecapService.createMonthlyRecap(
					stepExecution.getJobParameters().getString("targetMonth"),
					statsStore.get(stepExecution.getJobExecutionId()));
				return RepeatStatus.FINISHED;
			}, transactionManager)
			.build();
	}
}
