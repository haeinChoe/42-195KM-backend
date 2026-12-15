package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com._42195km.msa.userrecapservice.application.service.RecapLinkService;
import com._42195km.msa.userrecapservice.application.service.RecapLinkService.LinkIssueTarget;
import com._42195km.msa.userrecapservice.application.service.RecapMailContentFactory;
import com._42195km.msa.userrecapservice.application.service.client.UserEmailClient;
import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository.DeliveryOutcome;
import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository.DeliveryTarget;
import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender;
import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender.RecapMailMessage;
import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender.RecapMailSendException;
import com._42195km.msa.userrecapservice.infrastructure.delivery.RecapDeliveryProperties;
import com._42195km.msa.userrecapservice.infrastructure.delivery.RecapDeliveryRateLimiter;

import lombok.extern.slf4j.Slf4j;

/**
 * 발송 워커 한 개(맡은 outbox id 구간)의 일. {@link RecapFileUploadTasklet}과 같이
 * ResourcelessTransactionManager 아래에서 돌며, 외부 HTTP/SES 호출 동안 DB 연결을 잡지 않는다.
 *
 * <ol>
 *   <li>짧은 읽기 트랜잭션: 다음 발송 대상 행 읽기(키셋 lastId).</li>
 *   <li>트랜잭션 밖: user-service에서 이메일 일괄 조회 → 이메일 없으면 SKIPPED 분류.</li>
 *   <li>짧은 쓰기 트랜잭션: 메일을 보낼 대상의 p_recap_link 토큰을 미리 일괄 저장.</li>
 *   <li>트랜잭션 밖: 공유 속도 제한기를 거쳐 SES 메일 발송(일시 오류 지수 백오프 재시도).</li>
 *   <li>짧은 쓰기 트랜잭션: SENT / FAILED / SKIPPED 결과 일괄 반영.</li>
 * </ol>
 */
@Slf4j
public class RecapDeliverySendTasklet implements Tasklet {

	private final String targetMonth;
	private final long publicationId;
	private final long maxId;
	private final boolean includeFailed;
	private final RecapDeliveryProperties properties;
	private final RecapDeliveryTargetRepository deliveryTargetRepository;
	private final UserEmailClient userEmailClient;
	private final RecapLinkService recapLinkService;
	private final RecapMailSender mailSender;
	private final RecapDeliveryRateLimiter rateLimiter;
	private final Clock clock;
	private final TransactionTemplate readTransaction;
	private final TransactionTemplate writeTransaction;

	private long lastId;

	public RecapDeliverySendTasklet(
		String targetMonth, long publicationId, long minId, long maxId, boolean includeFailed,
		RecapDeliveryProperties properties,
		RecapDeliveryTargetRepository deliveryTargetRepository,
		UserEmailClient userEmailClient,
		RecapLinkService recapLinkService,
		RecapMailSender mailSender,
		RecapDeliveryRateLimiter rateLimiter,
		Clock clock,
		PlatformTransactionManager transactionManager
	) {
		this.targetMonth = targetMonth;
		this.publicationId = publicationId;
		this.maxId = maxId;
		this.includeFailed = includeFailed;
		this.properties = properties;
		this.deliveryTargetRepository = deliveryTargetRepository;
		this.userEmailClient = userEmailClient;
		this.recapLinkService = recapLinkService;
		this.mailSender = mailSender;
		this.rateLimiter = rateLimiter;
		this.clock = clock;
		this.lastId = minId - 1;
		this.readTransaction = new TransactionTemplate(transactionManager);
		this.readTransaction.setReadOnly(true);
		this.writeTransaction = new TransactionTemplate(transactionManager);
	}

	@Override
	public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
		List<DeliveryTarget> rows = readTransaction.execute(status ->
			deliveryTargetRepository.findDeliverableTargets(
				publicationId, lastId, maxId, includeFailed, properties.chunkSize()));
		if (rows == null || rows.isEmpty()) {
			return RepeatStatus.FINISHED;
		}

		// 트랜잭션 밖: 이메일 일괄 조회
		List<UUID> userIds = rows.stream().map(DeliveryTarget::userId).toList();
		Map<UUID, String> emailsByUser = userEmailClient.findEmailsByUserIds(userIds);

		List<DeliveryOutcome> outcomes = new ArrayList<>(rows.size());
		List<SendItem> sendItems = new ArrayList<>();
		List<LinkIssueTarget> linkTargets = new ArrayList<>();
		int skippedCount = 0;

		for (DeliveryTarget row : rows) {
			String email = emailsByUser.get(row.userId());
			if (email == null || email.isBlank()) {
				outcomes.add(DeliveryOutcome.skipped(row.id(), row.attemptCount(), "수신 이메일 없음 또는 탈퇴 사용자"));
				skippedCount++;
				continue;
			}
			sendItems.add(new SendItem(row, email));
			linkTargets.add(new LinkIssueTarget(row.id(), row.userId()));
		}

		// 짧은 쓰기 트랜잭션: 발송 성공 후 크래시로 링크 404가 나지 않도록 토큰을 발송 전에 저장한다
		Map<Long, String> tokensByOutboxId = writeTransaction.execute(
			status -> recapLinkService.issueBatch(linkTargets, targetMonth));

		// 트랜잭션 밖: 공유 속도 제한기 + SES 발송 + 재시도
		int sentCount = 0;
		int failedCount = 0;
		for (SendItem item : sendItems) {
			String token = tokensByOutboxId != null ? tokensByOutboxId.get(item.target().id()) : null;
			DeliveryOutcome outcome = sendWithRetry(item, token);
			outcomes.add(outcome);
			if (outcome.status().name().equals("SENT")) {
				sentCount++;
			} else {
				failedCount++;
			}
		}

		// 짧은 쓰기 트랜잭션: 결과 일괄 반영
		LocalDateTime now = LocalDateTime.now(clock);
		writeTransaction.executeWithoutResult(status -> deliveryTargetRepository.applyOutcomes(outcomes, now));

		lastId = rows.get(rows.size() - 1).id();
		for (int i = 0; i < rows.size(); i++) {
			contribution.incrementReadCount();
		}
		contribution.incrementWriteCount(sentCount);
		contribution.incrementFilterCount(skippedCount);
		for (int i = 0; i < failedCount; i++) {
			contribution.incrementProcessSkipCount();
		}
		return RepeatStatus.CONTINUABLE;
	}

	private DeliveryOutcome sendWithRetry(SendItem item, String rawToken) {
		DeliveryTarget target = item.target();
		int maxAttempts = properties.maxSendAttempts();
		RecapMailMessage mail = RecapMailContentFactory.create(
			item.email(), targetMonth, properties.publicBaseUrl(), rawToken);

		int usedAttempts = 0;
		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			usedAttempts = attempt;
			rateLimiter.acquire();
			try {
				String messageId = mailSender.send(mail);
				return DeliveryOutcome.sent(target.id(), target.attemptCount() + usedAttempts, messageId);
			} catch (RecapMailSendException e) {
				if (!e.isRetryable() || attempt == maxAttempts) {
					log.warn("리캡 메일 발송 실패(중단): outboxId={}, userId={}, attempt={}/{}, retryable={}, error={}",
						target.id(), target.userId(), attempt, maxAttempts, e.isRetryable(), e.getMessage());
					return DeliveryOutcome.failed(target.id(), target.attemptCount() + usedAttempts, e.getMessage());
				}
				sleepBackoff(attempt);
			} catch (RuntimeException e) {
				log.warn("리캡 메일 발송 중 예기치 않은 오류: outboxId={}, userId={}, error={}",
					target.id(), target.userId(), e.getMessage(), e);
				return DeliveryOutcome.failed(target.id(), target.attemptCount() + usedAttempts, e.getMessage());
			}
		}
		return DeliveryOutcome.failed(target.id(), target.attemptCount() + usedAttempts, "알 수 없는 발송 실패");
	}

	private void sleepBackoff(int attempt) {
		Duration base = properties.retryBackoff();
		if (base.isZero()) {
			return;
		}
		long millis = base.toMillis() * (1L << Math.min(attempt - 1, 10));
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private record SendItem(DeliveryTarget target, String email) {
	}
}
