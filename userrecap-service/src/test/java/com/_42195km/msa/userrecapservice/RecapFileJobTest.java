package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.domain.model.RecapFileKey;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;

import jakarta.persistence.EntityManagerFactory;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;

/**
 * 리캡 파일 작업(recapFileJob)을 PostgreSQL(Testcontainers)과 S3 에뮬레이터(Floci)로 끝까지 돌려 확인한다:
 * 사용자마다 올바른 키/내용/콘텐츠 타입으로 한 개씩 올라가는지, 파티션이 모든 행을 정확히 한 번씩 처리하는지,
 * 중간에 실패해도 다시 돌리면 남은 것만 이어서 하는지, 처리 도중 재계산되면 FILES_READY가 되지 않는지, 리캡을 묶음당 쿼리 한 번으로 읽는지.
 * 파티션 4개, 묶음(chunk-size) 50으로 돌린다(작은 묶음으로 한 파티션이 묶음을 여러 번 도는 경로도 지나게 하려는 것이다).
 * 업로드 중 DB 연결을 잡지 않는지는 RecapFileConnectionTest가 본다.
 */
@SpringBootTest(properties = {
	"recap.file.grid-size=4",
	"recap.file.chunk-size=50",
	"spring.jpa.properties.hibernate.generate_statistics=true"
})
@Import({PostgresContainerConfig.class, FlociS3Config.class})
@SpringBatchTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapFileJobTest {

	private static final String MONTH = "2026-11";

	@Autowired
	private JobLauncherTestUtils jobLauncherTestUtils;

	@Autowired
	void selectRecapFileJob(JobLauncherTestUtils utils, @Qualifier("recapFileJob") Job recapFileJob) {
		utils.setJob(recapFileJob);
	}

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private EntityManagerFactory entityManagerFactory;

	@Autowired
	private RecapPublicationWriter publicationWriter;

	@Autowired
	private TransactionTemplate transactionTemplate;

	/** 실제 S3 구현을 감싼다. 호출을 세고, 필요할 때 N번째 호출에서 실패시키거나 끼어든다 */
	@MockitoSpyBean
	private RecapFileStorage storage;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	private RecapFileFixture fixture;

	@BeforeEach
	void clean() {
		fixture = new RecapFileFixture(jdbcTemplate);
		fixture.clearAll();
		FlociS3Config.clearBucket();
		reset(storage);
	}

	@Test
	@DisplayName("outbox 행마다 파일이 올바른 키와 콘텐츠 타입으로 하나씩 올라가고, 그 사용자의 값이 들어 있으며, 행이 모두 표시되고 발행이 FILES_READY가 된다")
	void uploadsOneFilePerOutboxRow() {
		long publicationId = fixture.calculated(MONTH, 7, "CALCULATED");

		Run execution = run(MONTH);

		assertThat(execution.status()).as(execution.failure())
			.isEqualTo(BatchStatus.COMPLETED);
		List<String> keys = FlociS3Config.listKeys("recaps/");
		assertThat(keys).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 7)
			.mapToObj(i -> RecapFileKey.of(MONTH, RecapFileFixture.user(i))).toList());

		for (int i = 1; i <= 7; i++) {
			String key = RecapFileKey.of(MONTH, RecapFileFixture.user(i));
			HeadObjectResponse head = FlociS3Config.S3.headObject(
				HeadObjectRequest.builder().bucket(FlociS3Config.BUCKET).key(key).build());
			assertThat(head.contentType()).isEqualTo("text/html; charset=UTF-8");

			String html = body(key);
			assertThat(html).contains("<meta charset=\"UTF-8\">", "2026년 11월 러닝 리캡")
				// 그 사용자의 누적 거리(i x 1.5 km)와 평균 거리, 페이스 문구
				.contains(RecapFileFixture.distanceText(i), "누적 거리", "평균 페이스")
				.contains(RecapFileFixture.paceText(i))
				// 사용자를 알아볼 수 있는 값(id)과 스크립트, 외부 주소는 없다
				.doesNotContain(RecapFileFixture.user(i).toString(), "<script", "http");
		}
		// 사용자마다 값이 다르다: 1번의 파일에 7번의 거리가 섞여 있지 않다
		assertThat(body(RecapFileKey.of(MONTH, RecapFileFixture.user(1)))).doesNotContain(RecapFileFixture.distanceText(7));

		assertThat(fixture.markedCount(publicationId)).isEqualTo(7);
		assertThat(jdbcTemplate.queryForObject("""
			select count(*) from p_recap_delivery_outbox
			where publication_id = ? and (file_uploaded_at is null or status <> 'PENDING')""", Integer.class,
			publicationId)).isZero();
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");
		assertThat(execution.steps().stream().map(StepExecution::getStepName))
			.contains("recapFilePrepareStep", "recapFileUploadStep", "recapFileCompleteStep");
	}

	@Test
	@DisplayName("파티션이 여러 개일 때 모든 행이 정확히 한 번씩 처리되고(중복도 누락도 없다), 워커가 실제로 서로 다른 스레드에서 돈다")
	void everyRowIsProcessedExactlyOnceAcrossPartitions() {
		int users = 1000;
		long publicationId = fixture.calculated(MONTH, users, "CALCULATED");
		List<String> putKeys = new CopyOnWriteArrayList<>();
		Set<String> threads = ConcurrentHashMap.newKeySet();
		doAnswer(invocation -> {
			putKeys.add(invocation.getArgument(0));
			threads.add(Thread.currentThread().getName());
			return invocation.callRealMethod();
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

		Run execution = run(MONTH);

		assertThat(execution.status()).isEqualTo(BatchStatus.COMPLETED);
		// 업로드 호출 수 = 행 수 = S3 객체 수. 키가 모두 다르다(같은 사용자를 두 번 올리지 않았다)
		assertThat(putKeys).hasSize(users);
		assertThat(Set.copyOf(putKeys)).hasSize(users);
		assertThat(FlociS3Config.listKeys("recaps/")).containsExactlyInAnyOrderElementsOf(putKeys);
		assertThat(fixture.markedCount(publicationId)).isEqualTo(users);

		// 파티션 워커 4개가 각자 맡은 구간을 처리하고 합이 전체와 같다
		List<StepExecution> workers = execution.steps().stream()
			.filter(s -> s.getStepName().startsWith("recapFileWorkerStep:")).toList();
		assertThat(workers).hasSize(4);
		assertThat(workers).allSatisfy(w -> assertThat(w.getStatus()).isEqualTo(BatchStatus.COMPLETED));
		assertThat(workers.stream().mapToLong(StepExecution::getWriteCount).sum()).isEqualTo(users);
		assertThat(workers).allSatisfy(w -> assertThat(w.getReadCount()).isBetween(200L, 300L));
		// 같은 스레드가 4개를 차례로 돈 것이 아니라 서로 다른 스레드에서 돌았다
		assertThat(threads).hasSizeGreaterThan(1);
		assertThat(threads).allSatisfy(t -> assertThat(t).startsWith("recap-file-"));
	}

	@Test
	@DisplayName("업로드가 도중에 실패하면 작업이 FAILED이고 일부 행만 표시되며, 다시 돌리면 표시되지 않은 행만 올리고 FILES_READY에 이른다")
	void failureMidRunThenRerunUploadsOnlyTheRest() {
		int users = 600;
		long publicationId = fixture.calculated(MONTH, users, "CALCULATED");
		AtomicInteger calls = new AtomicInteger();
		doAnswer(invocation -> {
			if (calls.incrementAndGet() == 250) {
				throw new IllegalStateException("S3 장애 흉내");
			}
			return invocation.callRealMethod();
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

		Run failed = run(MONTH);

		assertThat(failed.status()).isEqualTo(BatchStatus.FAILED);
		assertThat(failed.failure()).contains("S3 장애 흉내");
		// 완료 단계는 실행되지 않았다
		assertThat(failed.steps().stream().map(StepExecution::getStepName))
			.doesNotContain("recapFileCompleteStep");
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("CALCULATED");
		int markedAfterFailure = fixture.markedCount(publicationId);
		// 실패 전에 올린 행은 표시가 남아 있고(일부만 표시), 실패 뒤로는 하지 않았다
		assertThat(markedAfterFailure).isGreaterThan(0).isLessThan(users);
		int pendingBeforeRerun = fixture.pendingCount(publicationId);
		// 표시된 것은 올라가 있다 (올린 뒤에 표시하므로 표시된 행은 올라간 것의 부분집합이다)
		assertThat(FlociS3Config.listKeys("recaps/")).hasSizeGreaterThanOrEqualTo(markedAfterFailure);

		// 다시 돌린다: 이번에는 끝까지 간다. 호출 수를 세어 "남은 것만" 올리는지 확인한다
		reset(storage);
		List<String> putKeys = new CopyOnWriteArrayList<>();
		doAnswer(invocation -> {
			putKeys.add(invocation.getArgument(0));
			return invocation.callRealMethod();
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

		Run rerun = run(MONTH);

		assertThat(rerun.status()).as(rerun.failure()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(putKeys).hasSize(pendingBeforeRerun);
		assertThat(Set.copyOf(putKeys)).hasSize(pendingBeforeRerun);
		assertThat(fixture.pendingCount(publicationId)).isZero();
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(users);
	}

	@Test
	@Timeout(120)
	@DisplayName("한 묶음의 중간에서 업로드가 실패하면, 그 묶음에서 이미 올린 행은 표시되고 나머지는 표시되지 않으며, 다시 돌리면 남은 것만 올려 FILES_READY에 이른다")
	void failureInTheMiddleOfABatchMarksRowsAlreadyUploaded() {
		int users = 600;
		long publicationId = fixture.calculated(MONTH, users, "CALCULATED");
		// 파티션0의 첫 묶음(id가 작은 50행)에서 31번째 행의 업로드를 실패시킨다: 앞 30행은 이미 올라간 상태다
		List<Long> firstBatch = jdbcTemplate.queryForList("""
			select id from p_recap_delivery_outbox where publication_id = ? order by id limit 50""", Long.class,
			publicationId);
		List<Long> uploadedBeforeFailure = firstBatch.subList(0, 30);
		long failingId = firstBatch.get(30);
		List<Long> notReached = firstBatch.subList(31, 50);
		String failingKey = keyOf(failingId);
		doAnswer(invocation -> {
			if (failingKey.equals(invocation.getArgument(0))) {
				throw new IllegalStateException("S3 장애 흉내");
			}
			return invocation.callRealMethod();
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

		Run failed = run(MONTH);

		assertThat(failed.status()).isEqualTo(BatchStatus.FAILED);
		assertThat(failed.failure()).contains("S3 장애 흉내");
		assertThat(failed.steps().stream().map(StepExecution::getStepName)).doesNotContain("recapFileCompleteStep");
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("CALCULATED");
		Set<Long> marked = markedIds(publicationId);
		// 실패한 묶음에서 이미 올린 30행은 표시됐고, 실패한 행과 아직 닿지 않은 행은 표시되지 않았다
		assertThat(marked).containsAll(uploadedBeforeFailure).doesNotContain(failingId).doesNotContainAnyElementsOf(notReached);
		// 실패한 워커는 그 뒤 구간(파티션0의 나머지)을 하지 않았다. 다른 워커는 끝까지 갔다
		long rangeMin = firstBatch.get(0);
		long rangeMax = jdbcTemplate.queryForObject(
			"select max(id) from p_recap_delivery_outbox where publication_id = ?", Long.class, publicationId);
		long partitionSize = (rangeMax - rangeMin) / 4 + 1;
		assertThat(marked).noneMatch(id -> id > firstBatch.get(49) && id < rangeMin + partitionSize);
		assertThat(marked).hasSize(users - (int) pendingIds(publicationId).size());
		// 올라간 파일과 표시된 행이 정확히 같다: 올렸는데 표시 안 된 행도, 표시했는데 올리지 않은 행도 없다
		assertThat(FlociS3Config.listKeys("recaps/"))
			.containsExactlyInAnyOrderElementsOf(marked.stream().map(this::keyOf).toList());

		// 다시 돌린다: 표시되지 않은 행만 올리고 끝까지 간다
		reset(storage);
		List<String> putKeys = new CopyOnWriteArrayList<>();
		doAnswer(invocation -> {
			putKeys.add(invocation.getArgument(0));
			return invocation.callRealMethod();
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
		List<String> expectedKeys = pendingIds(publicationId).stream().map(this::keyOf).toList();

		Run rerun = run(MONTH);

		assertThat(rerun.status()).as(rerun.failure()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(putKeys).containsExactlyInAnyOrderElementsOf(expectedKeys);
		assertThat(putKeys).contains(failingKey).doesNotContainAnyElementsOf(uploadedBeforeFailure.stream().map(this::keyOf).toList());
		assertThat(fixture.pendingCount(publicationId)).isZero();
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(users);
	}

	@Test
	@Timeout(120)
	@DisplayName("구간 한가운데에 리캡 없는 행이 있어도 반복이 끝나고(같은 행을 다시 읽지 않는다), 뒤의 행은 올라가며, 그 행만 표시되지 않은 채 남고 건수가 기록된다")
	void rowsWithoutRecapInTheMiddleDoNotStopOrLoopTheWorker() {
		long publicationId = fixture.calculated(MONTH, 120, "CALCULATED");
		// 사용자 3과 60의 리캡만 지운다(outbox 행은 남는다). 둘 다 구간 한가운데이고 서로 다른 묶음/파티션에 걸린다
		jdbcTemplate.update("delete from p_recap where user_id in (?, ?)", RecapFileFixture.user(3),
			RecapFileFixture.user(60));

		Run run = run(MONTH);

		assertThat(run.status()).isEqualTo(BatchStatus.FAILED);
		assertThat(run.failure()).contains("파일이 아직 올라가지 않은 발송 대상이 2건");
		assertThat(run.steps().stream().filter(s -> s.getStepName().startsWith("recapFileWorkerStep:")))
			.allSatisfy(w -> assertThat(w.getStatus()).isEqualTo(BatchStatus.COMPLETED));
		// 읽은 행 = 120, 올린 행 = 118, 리캡이 없어 거른 행 = 2 (매니저 step이 워커들의 합을 가진다)
		StepExecution upload = run.steps().stream().filter(s -> s.getStepName().equals("recapFileUploadStep"))
			.findFirst().orElseThrow();
		assertThat(upload.getReadCount()).isEqualTo(120);
		assertThat(upload.getWriteCount()).isEqualTo(118);
		assertThat(upload.getFilterCount()).isEqualTo(2);
		assertThat(pendingIds(publicationId)).hasSize(2);
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(118);
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("CALCULATED");
	}

	@Test
	@DisplayName("업로드 도중 재계산이 outbox를 새 행으로 바꾸면, 완료 단계가 FILES_READY로 바꾸지 않고 작업이 FAILED가 된다 (다시 돌리면 FILES_READY)")
	void recalculationDuringRunPreventsFilesReady() {
		int users = 120;
		long publicationId = fixture.calculated(MONTH, users, "CALCULATED");
		AtomicInteger calls = new AtomicInteger();
		doAnswer(invocation -> {
			Object result = invocation.callRealMethod();
			if (calls.incrementAndGet() == users) {
				// 마지막 업로드 직후, 표시하기 전에 재계산이 끝났다: 옛 outbox가 지워지고 새 행(파일 미표시)이 생겼다
				fixture.simulateRecalculation(publicationId, MONTH);
			}
			return result;
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

		Run execution = run(MONTH);

		assertThat(execution.status()).isEqualTo(BatchStatus.FAILED);
		assertThat(execution.failure()).contains("파일이 아직 올라가지 않은 발송 대상이");
		// 발행은 FILES_READY가 되지 않았고, 새 outbox 행에는 파일이 올라갔다고 표시된 것이 없다
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("CALCULATED");
		assertThat(fixture.pendingCount(publicationId)).isGreaterThan(0);

		reset(storage);
		Run rerun = run(MONTH);
		assertThat(rerun.status()).as(rerun.failure()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");
		assertThat(fixture.pendingCount(publicationId)).isZero();
	}

	@Test
	@DisplayName("완료 처리(markFilesReady)는 표시 안 된 행이 있으면 거절하고, 없으면 FILES_READY로 바꾸며, 이미 FILES_READY면 그대로 둔다")
	void markFilesReadyRules() {
		long publicationId = fixture.calculated(MONTH, 5, "CALCULATED");

		assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(s -> publicationWriter.markFilesReady(MONTH)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("5건");
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("CALCULATED");

		jdbcTemplate.update("update p_recap_delivery_outbox set file_uploaded_at = now() where publication_id = ?",
			publicationId);
		transactionTemplate.executeWithoutResult(s -> publicationWriter.markFilesReady(MONTH));
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");

		// 이미 FILES_READY면 표시 안 된 행이 있어도(여기서는 일부러 만든다) 건드리지 않는다
		jdbcTemplate.update("update p_recap_delivery_outbox set file_uploaded_at = null where publication_id = ?",
			publicationId);
		transactionTemplate.executeWithoutResult(s -> publicationWriter.markFilesReady(MONTH));
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");

		// 발송이 시작된 달, 계산되지 않은 달은 거절한다
		jdbcTemplate.update("update p_recap_publication set status = 'DELIVERING' where target_month = ?", MONTH);
		assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(s -> publicationWriter.markFilesReady(MONTH)))
			.isInstanceOfSatisfying(CustomBusinessException.class,
				e -> assertThat(e.getCode()).isEqualTo(UserRecapServiceCode.RECAP_DELIVERY_ALREADY_STARTED));
		assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(s -> publicationWriter.markFilesReady("2020-01")))
			.isInstanceOfSatisfying(CustomBusinessException.class,
				e -> assertThat(e.getCode()).isEqualTo(UserRecapServiceCode.RECAP_NOT_CALCULATED));
		// 거절한 달에 빈 발행을 만들지 않았다
		assertThat(jdbcTemplate.queryForObject("select count(*) from p_recap_publication", Integer.class)).isEqualTo(1);
	}

	@Test
	@DisplayName("읽기 구간 안에 이미 표시된 행이 섞여 있어도 그 행은 다시 올리지 않고, 표시 안 된 행만 올린다")
	void skipsRowsAlreadyMarkedInsideTheRange() {
		long publicationId = fixture.calculated(MONTH, 200, "CALCULATED");
		// 짝수 id의 행은 이미 올라간 것으로 표시해 둔다 (표시 안 된 행과 번갈아 섞인다)
		jdbcTemplate.update("""
			update p_recap_delivery_outbox set file_uploaded_at = now() where publication_id = ? and id % 2 = 0""",
			publicationId);
		List<UUID> pendingUsers = jdbcTemplate.queryForList("""
			select user_id from p_recap_delivery_outbox
			where publication_id = ? and file_uploaded_at is null""", UUID.class, publicationId);
		List<String> putKeys = new CopyOnWriteArrayList<>();
		doAnswer(invocation -> {
			putKeys.add(invocation.getArgument(0));
			return invocation.callRealMethod();
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

		Run run = run(MONTH);

		assertThat(run.status()).as(run.failure()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(pendingUsers).hasSize(100);
		assertThat(putKeys).containsExactlyInAnyOrderElementsOf(
			pendingUsers.stream().map(u -> RecapFileKey.of(MONTH, u)).toList());
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(100);
		assertThat(fixture.pendingCount(publicationId)).isZero();
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("FILES_READY");
	}

	@Test
	@Timeout(120)
	@DisplayName("리캡이 없는 발송 대상이 있어도 작업이 죽지 않고 나머지는 올라가며, 그 행만 표시되지 않은 채 남고 FILES_READY는 되지 않는다")
	void rowWithoutRecapIsLeftUnmarkedWithoutCrashing() {
		long publicationId = fixture.calculated(MONTH, 120, "CALCULATED");
		// 리캡이 하나도 없는 사용자의 outbox 행 (재계산이 리캡만 바꾼 상황을 흉내 낸다)
		jdbcTemplate.update("""
			insert into p_recap_delivery_outbox (publication_id, user_id, status, attempt_count, created_at, updated_at)
			values (?, ?, 'PENDING', 0, now(), now())""", publicationId, RecapFileFixture.user(99_999));

		Run run = run(MONTH);

		// 올리기 단계(워커)는 모두 정상 종료하고, 표시되지 않은 행이 남았다는 이유로 마지막 단계에서 멈춘다
		assertThat(run.steps().stream().filter(s -> s.getStepName().startsWith("recapFileWorkerStep:")))
			.allSatisfy(w -> assertThat(w.getStatus()).isEqualTo(BatchStatus.COMPLETED));
		assertThat(run.steps().stream().filter(s -> s.getStepName().equals("recapFileUploadStep")).findFirst()
			.orElseThrow().getFilterCount()).isEqualTo(1);
		assertThat(run.status()).isEqualTo(BatchStatus.FAILED);
		assertThat(run.failure()).contains("파일이 아직 올라가지 않은 발송 대상이 1건");
		assertThat(fixture.markedCount(publicationId)).isEqualTo(120);
		assertThat(fixture.pendingCount(publicationId)).isEqualTo(1);
		assertThat(FlociS3Config.listKeys("recaps/")).hasSize(120);
		assertThat(fixture.publicationStatus(MONTH)).isEqualTo("CALCULATED");
	}

	@Test
	@DisplayName("리캡은 사용자마다가 아니라 묶음(chunk-size)마다 쿼리 한 번으로 읽는다 (묶음 수만큼만 쿼리가 나간다)")
	void readsRecapsWithOneQueryPerChunk() {
		int users = 410;
		fixture.calculated(MONTH, users, "CALCULATED");
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();

		Run execution = run(MONTH);

		assertThat(execution.status()).isEqualTo(BatchStatus.COMPLETED);
		// 기대하는 쿼리 수: 파티션마다 ceil(읽은 수 / 묶음 크기)번. 마지막 묶음이 짧아도 한 번이고, 읽을 행이 없어 끝나는 마지막 호출은 리캡을 읽지 않는다
		long expected = execution.steps().stream()
			.filter(s -> s.getStepName().startsWith("recapFileWorkerStep:"))
			.mapToLong(s -> (s.getReadCount() + 49) / 50).sum();
		long recapQueries = java.util.Arrays.stream(statistics.getQueries())
			.filter(q -> q.matches("(?s).*\\bfrom Recap\\b.*"))
			.mapToLong(q -> statistics.getQueryStatistics(q).getExecutionCount()).sum();
		assertThat(expected).isBetween(9L, 16L);
		assertThat(recapQueries).as("리캡 조회 쿼리 수").isEqualTo(expected);
		assertThat(recapQueries).isLessThan(users / 10);
	}

	private Set<Long> markedIds(long publicationId) {
		return new HashSet<>(jdbcTemplate.queryForList("""
			select id from p_recap_delivery_outbox where publication_id = ? and file_uploaded_at is not null""",
			Long.class, publicationId));
	}

	private List<Long> pendingIds(long publicationId) {
		return jdbcTemplate.queryForList("""
			select id from p_recap_delivery_outbox where publication_id = ? and file_uploaded_at is null""",
			Long.class, publicationId);
	}

	/** outbox 행 id가 가리키는 사용자의 S3 키 */
	private String keyOf(long outboxId) {
		UUID userId = jdbcTemplate.queryForObject("select user_id from p_recap_delivery_outbox where id = ?",
			UUID.class, outboxId);
		return RecapFileKey.of(MONTH, userId);
	}

	/**
	 * 작업을 끝까지 실행한다. JobExecution을 그대로 돌려주면 안 된다: @SpringBatchTest의 리스너가 테스트 클래스에서
	 * "JobExecution을 돌려주는 메서드"를 찾아 인자 없이 부르기 때문이다.
	 */
	private Run run(String month) {
		try {
			JobExecution execution = jobLauncherTestUtils.launchJob(new JobParametersBuilder()
				.addString("targetMonth", month)
				.addLong("time", System.nanoTime())
				.toJobParameters());
			// 실패 원인은 잡과 step의 exitDescription(스택 트레이스)에 있다
			String failure = execution.getAllFailureExceptions() + " " + execution.getExitStatus().getExitDescription()
				+ " " + execution.getStepExecutions().stream()
				.map(st -> st.getExitStatus().getExitDescription()).toList();
			return new Run(execution.getStatus(), failure, List.copyOf(execution.getStepExecutions()));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private record Run(BatchStatus status, String failure, List<StepExecution> steps) {
	}

	private String body(String key) {
		return FlociS3Config.S3.getObject(GetObjectRequest.builder().bucket(FlociS3Config.BUCKET).key(key).build(),
			ResponseTransformer.toBytes()).asString(StandardCharsets.UTF_8);
	}
}
