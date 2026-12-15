package com._42195km.msa.userrecapservice.infrastructure.job.config;

import java.time.Clock;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobExecutionListener;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.ExecutionContextPromotionListener;
import org.springframework.batch.core.partition.PartitionHandler;
import org.springframework.batch.core.partition.support.Partitioner;
import org.springframework.batch.core.partition.support.TaskExecutorPartitionHandler;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.support.transaction.ResourcelessTransactionManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import com._42195km.msa.userrecapservice.application.service.RecapLinkService;
import com._42195km.msa.userrecapservice.application.service.client.UserEmailClient;
import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;
import com._42195km.msa.userrecapservice.infrastructure.delivery.RecapDeliveryProperties;
import com._42195km.msa.userrecapservice.infrastructure.delivery.RecapDeliveryRateLimiter;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapDeliveryCompleteTasklet;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapDeliveryPartitioner;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapDeliveryPrepareTasklet;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapDeliverySendTasklet;

import lombok.extern.slf4j.Slf4j;

/**
 * 월간 리캡 메일 발송 잡(3단계): 준비(DELIVERING 전환) -> 발송(outbox id 범위 파티션 + ResourcelessTransactionManager) -> 완료(COMPLETED 전환).
 */
@Configuration
@Slf4j
public class RecapDeliveryJobConfig {

	public static final String JOB_NAME = "recapDeliveryJob";

	private static final String PREPARE_STEP = "recapDeliveryPrepareStep";
	private static final String SEND_STEP = "recapDeliverySendStep";
	private static final String WORKER_STEP = "recapDeliveryWorkerStep";
	private static final String COMPLETE_STEP = "recapDeliveryCompleteStep";

	@Bean
	public Job recapDeliveryJob(JobRepository jobRepository, Step recapDeliveryPrepareStep, Step recapDeliverySendStep,
		Step recapDeliveryCompleteStep) {
		return new JobBuilder(JOB_NAME, jobRepository)
			.listener(new JobExecutionListener() {
				@Override
				public void afterJob(JobExecution jobExecution) {
					log.info("recapDeliveryJob 종료: targetMonth={}, jobExecutionId={}, status={}",
						jobExecution.getJobParameters().getString("targetMonth"), jobExecution.getId(),
						jobExecution.getStatus());
				}
			})
			.start(recapDeliveryPrepareStep)
			.next(recapDeliverySendStep)
			.next(recapDeliveryCompleteStep)
			.build();
	}

	@Bean
	public Step recapDeliveryPrepareStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
		RecapPublicationWriter publicationWriter, RecapDeliveryProperties properties) {
		ExecutionContextPromotionListener promotion = new ExecutionContextPromotionListener();
		promotion.setKeys(new String[] {"publicationId"});
		return new StepBuilder(PREPARE_STEP, jobRepository)
			.tasklet(new RecapDeliveryPrepareTasklet(publicationWriter, properties), transactionManager)
			.listener(promotion)
			.build();
	}

	@Bean
	public Step recapDeliverySendStep(JobRepository jobRepository, Partitioner recapDeliveryPartitioner,
		PartitionHandler recapDeliveryPartitionHandler) {
		return new StepBuilder(SEND_STEP, jobRepository)
			.partitioner(WORKER_STEP, recapDeliveryPartitioner)
			.partitionHandler(recapDeliveryPartitionHandler)
			.build();
	}

	@Bean
	@StepScope
	public RecapDeliveryPartitioner recapDeliveryPartitioner(
		@Value("#{jobExecutionContext['publicationId']}") Long publicationId,
		@Value("#{jobParameters['retryFailed'] ?: 'false'}") String retryFailed,
		RecapDeliveryTargetRepository deliveryTargetRepository) {
		return new RecapDeliveryPartitioner(publicationId, Boolean.parseBoolean(retryFailed), deliveryTargetRepository);
	}

	@Bean
	public RecapDeliveryPartitionPool recapDeliveryPartitionPool(RecapDeliveryProperties properties) {
		return new RecapDeliveryPartitionPool(properties.gridSize());
	}

	@Bean
	public PartitionHandler recapDeliveryPartitionHandler(Step recapDeliveryWorkerStep,
		RecapDeliveryPartitionPool pool, RecapDeliveryProperties properties) throws Exception {
		TaskExecutorPartitionHandler handler = new TaskExecutorPartitionHandler();
		handler.setStep(recapDeliveryWorkerStep);
		handler.setTaskExecutor(pool.executor());
		handler.setGridSize(properties.gridSize());
		handler.afterPropertiesSet();
		return handler;
	}

	@Bean
	public Step recapDeliveryWorkerStep(JobRepository jobRepository, RecapDeliverySendTasklet recapDeliverySendTasklet) {
		return new StepBuilder(WORKER_STEP, jobRepository)
			.tasklet(recapDeliverySendTasklet, new ResourcelessTransactionManager())
			.build();
	}

	@Bean
	@StepScope
	public RecapDeliverySendTasklet recapDeliverySendTasklet(
		@Value("#{jobParameters['targetMonth']}") String targetMonth,
		@Value("#{jobParameters['retryFailed'] ?: 'false'}") String retryFailed,
		@Value("#{jobExecutionContext['publicationId']}") Long publicationId,
		@Value("#{stepExecutionContext['minId']}") Long minId,
		@Value("#{stepExecutionContext['maxId']}") Long maxId,
		RecapDeliveryProperties properties,
		RecapDeliveryTargetRepository deliveryTargetRepository,
		UserEmailClient userEmailClient,
		RecapLinkService recapLinkService,
		RecapMailSender mailSender,
		RecapDeliveryRateLimiter rateLimiter,
		Clock recapClock,
		PlatformTransactionManager transactionManager) {
		return new RecapDeliverySendTasklet(
			targetMonth, publicationId, minId, maxId, Boolean.parseBoolean(retryFailed),
			properties, deliveryTargetRepository, userEmailClient, recapLinkService, mailSender, rateLimiter,
			recapClock, transactionManager);
	}

	@Bean
	public Step recapDeliveryCompleteStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
		RecapPublicationWriter publicationWriter) {
		return new StepBuilder(COMPLETE_STEP, jobRepository)
			.tasklet(new RecapDeliveryCompleteTasklet(publicationWriter), transactionManager)
			.build();
	}
}
