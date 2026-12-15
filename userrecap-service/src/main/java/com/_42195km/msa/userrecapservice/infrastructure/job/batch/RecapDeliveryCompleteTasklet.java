package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;

import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 발송 배치 3단계: 발행을 잠그고 PENDING/FAILED가 0건일 때만 COMPLETED로 바꾼다.
 * 하나라도 남아 있으면 DELIVERING으로 두고 예외를 던져 잡을 FAILED로 끝낸다(A안).
 */
@Slf4j
@RequiredArgsConstructor
public class RecapDeliveryCompleteTasklet implements Tasklet {

	private final RecapPublicationWriter publicationWriter;

	@Override
	public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
		String targetMonth = contribution.getStepExecution().getJobParameters().getString("targetMonth");
		publicationWriter.completeDelivery(targetMonth);
		log.info("리캡 메일 발송 작업을 마쳤습니다(발행은 COMPLETED): targetMonth={}", targetMonth);
		return RepeatStatus.FINISHED;
	}
}
