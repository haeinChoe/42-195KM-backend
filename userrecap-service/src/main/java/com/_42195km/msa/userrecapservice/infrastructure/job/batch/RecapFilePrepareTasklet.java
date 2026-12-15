package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;

import com._42195km.msa.userrecapservice.application.service.RecapFileJobGuard;
import com._42195km.msa.userrecapservice.domain.model.RecapPublication;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationRepository;
import com._42195km.msa.userrecapservice.infrastructure.file.RecapFileProperties;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 1단계: 그 달의 발행이 파일을 만들 수 있는 상태인지 확인하고, 이후 단계가 쓸 발행 id를 알려 준다.
 *
 * <p>작업을 시작할 때 launcher도 같은 확인을 하지만, 시작을 기다리는 사이(스레드 풀 대기열) 상태가 바뀔 수 있어서 여기서 다시 한다.
 * 발행 id는 step의 실행 컨텍스트에 넣고, 잡 실행 컨텍스트로 올리는 일은 step 리스너(ExecutionContextPromotionListener)가 한다.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class RecapFilePrepareTasklet implements Tasklet {

	static final String PUBLICATION_ID = "publicationId";

	private final RecapPublicationRepository publicationRepository;
	private final RecapFileProperties properties;

	@Override
	public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
		StepExecution stepExecution = contribution.getStepExecution();
		String targetMonth = stepExecution.getJobParameters().getString("targetMonth");

		if (!properties.s3().hasBucket()) {
			// 기동은 막지 않았으므로(RecapFileConfig) 여기서 이유를 분명히 알리고 멈춘다. 상태 조회 API가 이 메시지를 보여 준다
			throw new IllegalStateException("recap.file.s3.bucket(RECAP_FILE_BUCKET)이 설정되지 않아 리캡 파일을 올릴 수 없습니다");
		}
		RecapPublication publication = RecapFileJobGuard.requireBuildable(
			publicationRepository.findByTargetMonth(targetMonth));

		stepExecution.getExecutionContext().putLong(PUBLICATION_ID, publication.getId());
		log.info("리캡 파일 작업을 준비했습니다: targetMonth={}, publicationId={}, status={}, recipientCount={}",
			targetMonth, publication.getId(), publication.getStatus(), publication.getRecipientCount());
		return RepeatStatus.FINISHED;
	}
}
