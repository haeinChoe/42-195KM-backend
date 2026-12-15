package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com._42195km.msa.userrecapservice.application.dto.RecapFileView;
import com._42195km.msa.userrecapservice.application.service.RecapFileViewFactory;
import com._42195km.msa.userrecapservice.application.service.RecapHtmlRenderer;
import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.model.RecapFileKey;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileTargetRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileTargetRepository.PendingTarget;
import com._42195km.msa.userrecapservice.domain.repository.UserRecapRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * 파티션 워커 한 개(맡은 id 구간 하나)의 일. 되풀이되는 tasklet이라 execute 한 번이 사용자 chunkSize명 한 묶음(배치)이다:
 * <ol>
 *   <li>짧은 읽기 트랜잭션: 다음 대상 행과 그 사용자들의 리캡을 읽고 커밋한다(연결 반환).</li>
 *   <li>트랜잭션도 DB 접근도 없이: HTML을 만들어 S3에 올린다(네트워크 대기).</li>
 *   <li>짧은 쓰기 트랜잭션: 올린 행에 file_uploaded_at을 표시한다.</li>
 * </ol>
 *
 * <p><b>왜 청크(chunk) step이 아닌가.</b> 청크 step은 읽기, 쓰기(업로드 포함), 표시를 한 DB 트랜잭션에 넣는다. 그러면 워커마다
 * 100건의 S3 업로드 내내 DB 연결이 "idle in transaction"으로 묶여, 워커 수(grid-size)가 DB 커넥션 풀 크기에 묶인다.
 * 업로드는 DB를 쓰지 않는 네트워크 대기이므로 트랜잭션 밖으로 뺀다. 이 step은 Spring Batch의 ResourcelessTransactionManager를
 * 쓴다(Spring Batch 레퍼런스 "Configuring a Step &gt; TaskletStep"의 트랜잭션 설정): step이 DB 트랜잭션을 열지 않으므로
 * DB 접근은 이 클래스가 명시한 트랜잭션 안에서만 일어난다.</p>
 *
 * <p><b>함정: 트랜잭션 동기화.</b> ResourcelessTransactionManager는 트랜잭션 동기화(synchronization)를 끄지 않는다. 동기화가
 * 켜진 스레드에서 명시한 트랜잭션 밖의 JPA/JDBC 접근은 연결(EntityManager)을 스레드에 묶어 tasklet 호출이 끝날 때까지
 * 놓지 않을 수 있다(조용히 위 문제가 되살아난다). 그래서 이 클래스의 DB 접근은 모두 아래 두 TransactionTemplate 안에 둔다.
 * RecapFileTargetRepository의 두 메서드는 트랜잭션이 없으면 예외를 던지고(MANDATORY), 나머지는
 * RecapFileConnectionTest가 업로드 중 DB 연결 사용량이 0인지 확인한다.</p>
 *
 * <p><b>표시와 step 메타데이터는 따로 커밋된다.</b> 청크 step에서는 표시와 step 진행 기록(읽은 수, 실행 컨텍스트)이 한 트랜잭션에
 * 있었지만 이제 아니다: 표시는 여기서 커밋하고, step 기록은 Spring Batch가 별도로 저장한다. 그 사이에 죽어도 문제없다.
 * 다시 돌릴 때는 새 JobInstance가 되어 step 기록을 이어받지 않고, 어디까지 했는지는 outbox의 file_uploaded_at이 정확히 알려
 * 주며(표시 안 된 행만 읽는다), 업로드는 같은 키를 덮어쓰기 때문이다(멱등).</p>
 *
 * <p><b>올린 뒤에 표시하는 순서가 의도다.</b> 올리고 나서 표시하기 전에 죽으면 그 행은 표시되지 않은 채로 남아 다시 돌릴 때 같은
 * 키에 같은 내용을 덮어쓴다. 반대로 표시를 먼저 하면 죽었을 때 파일이 없는데 완료로 보이는 행이 생겨 되돌릴 수 없다.</p>
 *
 * <p><b>일부만 올리고 실패하면</b> 이미 올린 행은 표시한 뒤 예외를 다시 던져 step을 실패시킨다(건너뛰기 skip은 쓰지 않는다:
 * 파일이 없는 사용자에게 메일 링크를 보내면 안 되고, 일부를 조용히 빼면 완료를 판단할 수 없다). 다시 돌리면 실패한 행과 남은 행만 한다.
 * 청크 step일 때는 한 청크 전체가 롤백되어 올라간 파일이 표시 없이 남았고 다시 돌릴 때 모두 덮어썼다.</p>
 *
 * <p>인스턴스는 파티션(워커 step 실행)마다 하나다(@StepScope). lastId는 그 워커 스레드만 쓰므로 동기화하지 않는다.</p>
 */
@Slf4j
public class RecapFileUploadTasklet implements Tasklet {

	private final String targetMonth;
	private final long publicationId;
	private final long maxId;
	private final int chunkSize;
	private final RecapFileTargetRepository fileTargetRepository;
	private final UserRecapRepository userRecapRepository;
	private final RecapHtmlRenderer renderer;
	private final RecapFileStorage storage;
	private final TransactionTemplate readTransaction;
	private final TransactionTemplate writeTransaction;

	/**
	 * 지금까지 읽은 마지막 행의 id. 다음 읽기는 이보다 큰 id만 본다(키셋). 리캡이 없어 표시하지 않은 행도 읽은 것으로 쳐서
	 * 넘어간다: 안 그러면 표시되지 않은 그 행을 매번 다시 읽어 반복이 끝나지 않는다.
	 */
	private long lastId;

	public RecapFileUploadTasklet(String targetMonth, long publicationId, long minId, long maxId, int chunkSize,
		RecapFileTargetRepository fileTargetRepository, UserRecapRepository userRecapRepository,
		RecapHtmlRenderer renderer, RecapFileStorage storage, PlatformTransactionManager transactionManager) {
		this.targetMonth = targetMonth;
		this.publicationId = publicationId;
		this.maxId = maxId;
		this.chunkSize = chunkSize;
		this.lastId = minId - 1;
		this.fileTargetRepository = fileTargetRepository;
		this.userRecapRepository = userRecapRepository;
		this.renderer = renderer;
		this.storage = storage;
		this.readTransaction = new TransactionTemplate(transactionManager);
		this.readTransaction.setReadOnly(true);
		this.writeTransaction = new TransactionTemplate(transactionManager);
	}

	@Override
	public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
		// 1. 읽기: 다음 묶음의 행과 그 사용자들의 리캡. 이 블록이 끝나면 연결이 풀로 돌아간다
		Batch batch = readTransaction.execute(status -> readNextBatch());
		if (batch.rows().isEmpty()) {
			return RepeatStatus.FINISHED;
		}

		// 2. 올리기: DB를 쓰지 않는다. 일부만 올리고 실패하면 올린 것은 표시하고 다시 던진다
		List<Long> uploaded = new ArrayList<>();
		List<Long> withoutRecap = new ArrayList<>();
		try {
			for (PendingTarget row : batch.rows()) {
				Optional<RecapFileView> view = RecapFileViewFactory.create(targetMonth,
					batch.recapsByUser().getOrDefault(row.userId(), List.of()));
				if (view.isEmpty()) {
					// 발송 대상(outbox)에는 있는데 보여 줄 리캡이 없다. 계산(재계산)이 그 사이 리캡만 바꾼 경우에 생길 수 있다.
					// 작업 전체를 죽이지 않고 이 행만 표시하지 않은 채 남긴다. 마지막 단계가 "표시 안 된 행이 남았다"고 거절하므로
					// FILES_READY가 되지 않고, 원인을 고친 뒤 다시 돌리면 이 행부터 이어서 처리한다
					withoutRecap.add(row.id());
					continue;
				}
				storage.put(RecapFileKey.of(targetMonth, row.userId()), renderer.render(view.get()));
				uploaded.add(row.id());
			}
		} catch (RuntimeException | Error e) {
			markAfterFailure(uploaded, e);
			throw e;
		}

		// 3. 표시: 올린 행에 file_uploaded_at을 기록한다
		int marked = mark(uploaded);
		if (marked != uploaded.size()) {
			// 올린 행이 표시 전에 사라졌다 = 그 사이 재계산이 outbox를 새 행으로 바꿨다. 새 행은 표시되지 않은 채이므로
			// 마지막 단계가 FILES_READY를 거절하고, 다시 돌리면 새 행의 파일을 올린다. 방금 올린 파일은 곧 덮어써진다
			log.warn("올린 파일 {}건 중 {}건만 표시됐습니다(재계산으로 outbox가 바뀐 것으로 보입니다): targetMonth={}",
				uploaded.size(), marked, targetMonth);
		}
		if (!withoutRecap.isEmpty()) {
			log.warn("리캡이 없어 파일을 올리지 못한 발송 대상이 있습니다(표시하지 않고 남김): targetMonth={}, outboxIds={}",
				targetMonth, withoutRecap);
		}

		// 4. 다음 읽기는 읽은 마지막 행 뒤부터. 건수는 상태 조회 API가 보여 준다(read는 읽은 행, write는 올린 행, filter는 리캡 없는 행)
		lastId = batch.rows().get(batch.rows().size() - 1).id();
		for (int i = 0; i < batch.rows().size(); i++) {
			contribution.incrementReadCount();
		}
		contribution.incrementWriteCount(uploaded.size());
		contribution.incrementFilterCount(withoutRecap.size());
		return RepeatStatus.CONTINUABLE;
	}

	/** 읽기 트랜잭션 안에서만 부른다. 행이 없으면 리캡도 읽지 않는다 */
	private Batch readNextBatch() {
		List<PendingTarget> rows = fileTargetRepository.findPendingTargets(publicationId, lastId, maxId, chunkSize);
		if (rows.isEmpty()) {
			return new Batch(rows, Map.of());
		}
		List<UUID> userIds = rows.stream().map(PendingTarget::userId).toList();
		// 사용자마다 따로 읽으면 묶음 크기만큼 쿼리가 나간다. 묶음의 모든 사용자를 IN 하나로 읽고 메모리에서 나눈다
		Map<UUID, List<Recap>> recapsByUser = userRecapRepository.findByTargetMonthAndUserIdIn(targetMonth, userIds)
			.stream()
			.collect(Collectors.groupingBy(Recap::getUserId));
		return new Batch(rows, recapsByUser);
	}

	/** 짧은 쓰기 트랜잭션 하나로 표시한다. 표시할 행이 없으면 트랜잭션을 열지 않는다 */
	private int mark(List<Long> outboxIds) {
		if (outboxIds.isEmpty()) {
			return 0;
		}
		Integer marked = writeTransaction.execute(status ->
			fileTargetRepository.markFilesUploaded(outboxIds, LocalDateTime.now()));
		return marked == null ? 0 : marked;
	}

	/**
	 * 실패한 묶음에서 이미 올린 행을 표시한다. 표시가 또 실패해도 원래 실패(원인)를 가리지 않도록 그 예외는 원래 예외에 덧붙이기만 한다.
	 * 표시가 안 되면 올라간 파일이 표시 없이 남을 뿐이고, 다시 돌릴 때 같은 키를 덮어쓰므로 안전하다.
	 */
	private void markAfterFailure(List<Long> uploaded, Throwable cause) {
		try {
			int marked = mark(uploaded);
			log.warn("업로드 실패로 묶음을 중단합니다. 이미 올린 {}건 중 {}건을 표시했습니다: targetMonth={}", uploaded.size(), marked,
				targetMonth);
		} catch (RuntimeException markFailure) {
			cause.addSuppressed(markFailure);
		}
	}

	private record Batch(List<PendingTarget> rows, Map<UUID, List<Recap>> recapsByUser) {
	}
}
