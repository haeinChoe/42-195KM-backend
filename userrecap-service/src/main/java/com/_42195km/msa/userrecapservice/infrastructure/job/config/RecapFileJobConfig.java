package com._42195km.msa.userrecapservice.infrastructure.job.config;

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

import com._42195km.msa.userrecapservice.application.service.RecapHtmlRenderer;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileTargetRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;
import com._42195km.msa.userrecapservice.domain.repository.UserRecapRepository;
import com._42195km.msa.userrecapservice.infrastructure.file.RecapFileProperties;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapFileCompleteTasklet;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapFilePartitioner;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapFilePrepareTasklet;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapFileUploadTasklet;

import lombok.extern.slf4j.Slf4j;

/**
 * 월간 리캡 파일 잡(3단계): 준비(tasklet) -> 업로드(파티션: 구간마다 한 묶음씩 읽기, HTML 만들기, S3 업로드, 표시) -> 완료(tasklet).
 * 계산 잡(recapJob)이 만든 발행과 outbox를 읽어, 사용자마다 HTML 파일 하나를 S3에 올린다.
 *
 * <p>파티션은 한 JVM 안의 로컬 파티셔닝이다(Spring Batch 레퍼런스 "Scaling and Parallel Processing &gt; Partitioning"의
 * 매니저/워커 구조에서 워커를 TaskExecutorPartitionHandler로 같은 JVM의 스레드에 맡긴다). 원격 워커 없이 한 ECS 태스크 안에서
 * S3 업로드의 지연(네트워크 대기)을 겹쳐 처리량을 올리는 것이 목적이다. 워커는 업로드하는 동안 DB 연결을 잡지 않으므로(RecapFileUploadTasklet)
 * 워커 수(grid-size)가 DB 커넥션 풀 크기에 직접 묶이지 않는다.</p>
 */
@Configuration
@Slf4j
public class RecapFileJobConfig {

	/** 잡 이름. 실행 중 확인, 죽은 실행 정리, 상태 조회가 이 이름으로 실행 기록을 찾는다 */
	public static final String JOB_NAME = "recapFileJob";

	private static final String PREPARE_STEP = "recapFilePrepareStep";
	private static final String UPLOAD_STEP = "recapFileUploadStep";
	private static final String WORKER_STEP = "recapFileWorkerStep";
	private static final String COMPLETE_STEP = "recapFileCompleteStep";

	@Bean
	public Job recapFileJob(JobRepository jobRepository, Step recapFilePrepareStep, Step recapFileUploadStep,
		Step recapFileCompleteStep) {
		return new JobBuilder(JOB_NAME, jobRepository)
			.listener(new JobExecutionListener() {
				@Override
				public void afterJob(JobExecution jobExecution) {
					// 비동기로 돌므로 호출한 쪽이 결과를 볼 수 없다. 끝나는 시점에 여기서 남긴다
					log.info("recapFileJob 종료: targetMonth={}, jobExecutionId={}, status={}",
						jobExecution.getJobParameters().getString("targetMonth"), jobExecution.getId(),
						jobExecution.getStatus());
				}
			})
			.start(recapFilePrepareStep)
			.next(recapFileUploadStep)
			.next(recapFileCompleteStep)
			.build();
	}

	@Bean
	public Step recapFilePrepareStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
		RecapPublicationRepository publicationRepository, RecapFileProperties properties) {
		ExecutionContextPromotionListener promotion = new ExecutionContextPromotionListener();
		promotion.setKeys(new String[] {"publicationId"});
		return new StepBuilder(PREPARE_STEP, jobRepository)
			.tasklet(new RecapFilePrepareTasklet(publicationRepository, properties), transactionManager)
			// step 컨텍스트의 발행 id를 잡 컨텍스트로 올려, 뒤 단계가 #{jobExecutionContext['publicationId']}로 읽게 한다
			.listener(promotion)
			.build();
	}

	/** 매니저 step: outbox를 구간으로 나누고, 구간마다 워커 step 실행을 만들어 스레드 풀에 맡긴 뒤 모두 끝나기를 기다린다 */
	@Bean
	public Step recapFileUploadStep(JobRepository jobRepository, Partitioner recapFilePartitioner,
		PartitionHandler recapFilePartitionHandler) {
		return new StepBuilder(UPLOAD_STEP, jobRepository)
			.partitioner(WORKER_STEP, recapFilePartitioner)
			.partitionHandler(recapFilePartitionHandler)
			.build();
	}

	@Bean
	@StepScope
	public RecapFilePartitioner recapFilePartitioner(
		@Value("#{jobExecutionContext['publicationId']}") Long publicationId,
		RecapFileTargetRepository fileTargetRepository) {
		return new RecapFilePartitioner(publicationId, fileTargetRepository);
	}

	@Bean
	public RecapFilePartitionPool recapFilePartitionPool(RecapFileProperties properties) {
		return new RecapFilePartitionPool(properties.gridSize());
	}

	@Bean
	public PartitionHandler recapFilePartitionHandler(Step recapFileWorkerStep, RecapFilePartitionPool pool,
		RecapFileProperties properties) throws Exception {
		TaskExecutorPartitionHandler handler = new TaskExecutorPartitionHandler();
		handler.setStep(recapFileWorkerStep);
		handler.setTaskExecutor(pool.executor());
		handler.setGridSize(properties.gridSize());
		handler.afterPropertiesSet();
		return handler;
	}

	/**
	 * 워커 step: 맡은 id 구간을 되풀이 tasklet으로 한 묶음(chunkSize명)씩 처리한다(읽기, 올리기, 표시).
	 *
	 * <p>step의 트랜잭션 매니저로 ResourcelessTransactionManager를 쓰는 이유: 청크 step이나 일반 tasklet은 step이 연 DB 트랜잭션
	 * 안에서 실행되어, 올리는 동안(S3 네트워크 대기) DB 연결이 "idle in transaction"으로 묶인다. Resourceless는 실제 자원을 쓰지 않는
	 * 매니저라 step이 DB 트랜잭션을 열지 않는다. DB 접근은 tasklet이 명시한 짧은 트랜잭션 안에서만 일어난다.
	 * 주의: 이 매니저도 트랜잭션 동기화는 켠다. 명시한 트랜잭션 밖에서 DB에 접근하면 연결이 스레드에 묶일 수 있다(tasklet 설명 참고).
	 * step 진행 기록(JobRepository)은 이 매니저와 무관하게 자기 트랜잭션으로 저장된다.</p>
	 */
	@Bean
	public Step recapFileWorkerStep(JobRepository jobRepository, RecapFileUploadTasklet recapFileUploadTasklet) {
		return new StepBuilder(WORKER_STEP, jobRepository)
			.tasklet(recapFileUploadTasklet, new ResourcelessTransactionManager())
			.build();
	}

	/**
	 * 파티션(워커 step 실행)마다 하나씩 만들어진다(@StepScope). id 구간(minId, maxId)은 파티셔너가 step 실행 컨텍스트에 넣은 값이다.
	 * 한 묶음의 크기가 곧 리캡 IN 쿼리 한 번의 사용자 수이고, 올린 행을 표시하는 UPDATE 한 번의 행 수다.
	 */
	@Bean
	@StepScope
	public RecapFileUploadTasklet recapFileUploadTasklet(@Value("#{jobParameters['targetMonth']}") String targetMonth,
		@Value("#{jobExecutionContext['publicationId']}") Long publicationId,
		@Value("#{stepExecutionContext['minId']}") Long minId,
		@Value("#{stepExecutionContext['maxId']}") Long maxId,
		RecapFileProperties properties, RecapFileTargetRepository fileTargetRepository,
		UserRecapRepository userRecapRepository, RecapHtmlRenderer renderer, RecapFileStorage storage,
		PlatformTransactionManager transactionManager) {
		return new RecapFileUploadTasklet(targetMonth, publicationId, minId, maxId, properties.chunkSize(),
			fileTargetRepository, userRecapRepository, renderer, storage, transactionManager);
	}

	@Bean
	public Step recapFileCompleteStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
		RecapPublicationWriter publicationWriter) {
		return new StepBuilder(COMPLETE_STEP, jobRepository)
			.tasklet(new RecapFileCompleteTasklet(publicationWriter), transactionManager)
			.build();
	}
}
