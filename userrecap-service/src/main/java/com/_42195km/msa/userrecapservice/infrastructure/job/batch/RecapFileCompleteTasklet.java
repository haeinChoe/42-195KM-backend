package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;

import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 3단계: 모든 파일이 올라갔으면 발행을 FILES_READY로 바꾼다. 판단과 잠금은 RecapPublicationWriter.markFilesReady가 한다.
 * 이 tasklet은 트랜잭션 안에서 실행된다(step의 transactionManager). 발행 행의 잠금이 이 트랜잭션이 끝날 때까지 유지돼야
 * "표시 안 된 행이 0건"이라는 확인과 상태 변경 사이에 재계산이 끼어들지 못한다.
 */
@Slf4j
@RequiredArgsConstructor
public class RecapFileCompleteTasklet implements Tasklet {

	private final RecapPublicationWriter publicationWriter;

	@Override
	public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
		String targetMonth = contribution.getStepExecution().getJobParameters().getString("targetMonth");
		publicationWriter.markFilesReady(targetMonth);
		log.info("리캡 파일 작업을 마쳤습니다(발행은 FILES_READY): targetMonth={}", targetMonth);
		return RepeatStatus.FINISHED;
	}
}
