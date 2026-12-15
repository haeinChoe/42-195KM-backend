package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;

import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;
import com._42195km.msa.userrecapservice.infrastructure.delivery.RecapDeliveryProperties;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 발송 배치 1단계: 발송 필수 설정을 확인하고 발행을 잠근 뒤 DELIVERING 상태로 전환해 publicationId를 넘긴다.
 */
@Slf4j
@RequiredArgsConstructor
public class RecapDeliveryPrepareTasklet implements Tasklet {

	static final String PUBLICATION_ID = "publicationId";

	private final RecapPublicationWriter publicationWriter;
	private final RecapDeliveryProperties properties;

	@Override
	public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
		StepExecution stepExecution = contribution.getStepExecution();
		String targetMonth = stepExecution.getJobParameters().getString("targetMonth");

		if (!properties.hasPublicBaseUrl()) {
			throw new IllegalStateException("recap.delivery.public-base-url(RECAP_PUBLIC_BASE_URL)이 설정되지 않아 메일을 보낼 수 없습니다");
		}
		if (!properties.ses().hasFromAddress()) {
			throw new IllegalStateException("recap.delivery.ses.from-address(RECAP_DELIVERY_FROM_ADDRESS)가 설정되지 않아 메일을 보낼 수 없습니다");
		}

		long publicationId = publicationWriter.startDelivery(targetMonth);
		stepExecution.getExecutionContext().putLong(PUBLICATION_ID, publicationId);
		log.info("리캡 메일 발송 작업을 준비했습니다: targetMonth={}, publicationId={}", targetMonth, publicationId);
		return RepeatStatus.FINISHED;
	}
}
