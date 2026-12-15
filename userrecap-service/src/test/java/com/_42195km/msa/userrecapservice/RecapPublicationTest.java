package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationWriter;

/**
 * 계산 배치가 리캡을 교체하는 같은 트랜잭션 안에서 월별 발행(p_recap_publication)과 발송 대기열(p_recap_delivery_outbox)도
 * 함께 만드는지 확인한다: 행 수와 내용, 같은 달 재실행, 실패 시 전부 롤백, 트랜잭션 밖 호출 거절.
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
@SpringBatchTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapPublicationTest {

	private static final String MONTH = "2025-03";
	private static final String OTHER_MONTH = "2025-04";

	@Autowired
	private JobLauncherTestUtils jobLauncherTestUtils;

	/** 잡이 둘(recapJob, recapFileJob)이라 JobLauncherTestUtils가 어느 잡을 돌릴지 스스로 정하지 못한다. 계산 잡을 지정한다 */
	@Autowired
	void selectRecapJob(JobLauncherTestUtils utils, @Qualifier("recapJob") Job recapJob) {
		utils.setJob(recapJob);
	}

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private RecapPublicationWriter recapPublicationWriter;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	@BeforeEach
	void clean() {
		jdbcTemplate.update("delete from p_recap_link");
		jdbcTemplate.update("delete from p_recap_delivery_outbox");
		jdbcTemplate.update("delete from p_recap_publication");
		jdbcTemplate.update("delete from p_recap");
	}

	/** 실패를 심은 트리거가 다음 테스트에 남지 않게 한다 */
	@AfterEach
	void dropFailureTrigger() {
		jdbcTemplate.execute("drop trigger if exists fail_trigger on p_recap_publication");
		jdbcTemplate.execute("drop function if exists fail_after_outbox_insert()");
	}

	@Test
	@DisplayName("그 달에 리캡이 있는 사용자마다 PENDING outbox가 한 행씩 생기고, 발행은 CALCULATED와 같은 수를 가진다")
	void createsOnePendingOutboxRowPerUserWithRecaps() throws Exception {
		// 사용자 1203명(JDBC 배치 크기 500을 여러 번 넘는다). 사용자마다 기록이 1~3건이라 같은 사용자가 여러 번 나온다
		givenRunningRecords(records(users(1, 1203), 1.0, 3));

		assertThat(runJob(MONTH).status()).isEqualTo(BatchStatus.COMPLETED);

		int distinctUsers = jdbcTemplate.queryForObject(
			"select count(distinct user_id) from p_recap where target_month = ?", Integer.class, MONTH);
		assertThat(distinctUsers).isEqualTo(1203);
		// 리캡은 사용자 x 통계 2종이지만 outbox는 사용자당 한 행이다
		assertThat(count("p_recap")).isEqualTo(1203 * 2);
		assertThat(count("p_recap_delivery_outbox")).isEqualTo(distinctUsers);
		assertThat(outboxUsers(MONTH)).isEqualTo(users(1, 1203));

		// 발송 전 상태 그대로다: PENDING, 시도 0회, 파일·발송 시각·오류·메시지 id 없음
		assertThat(jdbcTemplate.queryForObject("""
			select count(*) from p_recap_delivery_outbox
			where status <> 'PENDING' or attempt_count <> 0 or file_uploaded_at is not null or sent_at is not null
				or last_error is not null or provider_message_id is not null
				or created_at is null or updated_at is null""", Integer.class)).isZero();

		Map<String, Object> publication = publication(MONTH);
		assertThat(publication.get("status")).isEqualTo("CALCULATED");
		assertThat(publication.get("recipient_count")).isEqualTo(distinctUsers);
		assertThat(publication.get("created_at")).isNotNull();
		assertThat(publication.get("updated_at")).isNotNull();
		assertThat(count("p_recap_publication")).isEqualTo(1);
	}

	@Test
	@DisplayName("달마다 발행이 따로 생기고, 한 달의 outbox에는 그 달의 사용자만 들어간다 (다른 달 재실행이 이웃 달을 건드리지 않는다)")
	void keepsOutboxSeparatePerMonth() throws Exception {
		givenRunningRecords(records(users(1, 10), 1.0, 1));
		runJob(MONTH);
		givenRunningRecords(records(users(6, 15), 1.0, 1));
		runJob(OTHER_MONTH);

		assertThat(count("p_recap_publication")).isEqualTo(2);
		assertThat(outboxUsers(MONTH)).isEqualTo(users(1, 10));
		assertThat(outboxUsers(OTHER_MONTH)).isEqualTo(users(6, 15));
		assertThat(publication(MONTH).get("recipient_count")).isEqualTo(10);
		assertThat(publication(OTHER_MONTH).get("recipient_count")).isEqualTo(10);
		// 두 달 모두에 있는 사용자(6~10)는 (발행, 사용자) 유니크 제약에 걸리지 않고 달마다 한 행씩 가진다
		assertThat(count("p_recap_delivery_outbox")).isEqualTo(20);
	}

	@Test
	@DisplayName("CALCULATED나 FILES_READY인 달을 다시 계산하면 outbox가 새로 만들어지고(중복 없음), 발행은 같은 행이 CALCULATED로 갱신된다")
	void rerunReplacesOutboxWithoutDuplicates() throws Exception {
		givenRunningRecords(records(users(1, 20), 1.0, 1));
		runJob(MONTH);
		Map<String, Object> first = publication(MONTH);
		Set<Long> firstOutboxIds = outboxIds(MONTH);
		// 파일이 만들어진 단계(FILES_READY)에서도 아직 메일이 나가지 않았으므로 다시 계산할 수 있다
		jdbcTemplate.update("update p_recap_publication set status = 'FILES_READY' where target_month = ?", MONTH);

		// 사용자 구성이 달라진 채로 재실행: 1~10은 빠지고 21~30이 들어온다
		givenRunningRecords(records(users(11, 30), 2.0, 1));
		assertThat(runJob(MONTH).status()).isEqualTo(BatchStatus.COMPLETED);

		assertThat(outboxUsers(MONTH)).isEqualTo(users(11, 30));
		// 같은 사용자가 두 번 들어간 행이 없다
		assertThat(jdbcTemplate.queryForObject("""
			select count(*) from (select user_id from p_recap_delivery_outbox group by publication_id, user_id
				having count(*) > 1) d""", Integer.class)).isZero();
		assertThat(count("p_recap_delivery_outbox")).isEqualTo(20);
		// 이전 행을 고쳐 쓴 것이 아니라 지우고 새로 만들었다 (id가 모두 새것)
		assertThat(outboxIds(MONTH)).doesNotContainAnyElementsOf(firstOutboxIds);

		Map<String, Object> second = publication(MONTH);
		assertThat(count("p_recap_publication")).isEqualTo(1);
		assertThat(second.get("id")).isEqualTo(first.get("id"));
		assertThat(second.get("created_at")).isEqualTo(first.get("created_at"));
		assertThat(second.get("status")).isEqualTo("CALCULATED");
		assertThat(second.get("recipient_count")).isEqualTo(20);
		assertThat((Timestamp)second.get("updated_at")).isAfter((Timestamp)first.get("updated_at"));
	}

	@Test
	@DisplayName("outbox까지 만든 뒤에 실패하면, 새 리캡도 발행·outbox 변경도 남지 않고 이전 달 상태가 그대로다")
	void rollsBackEverythingWhenFailingAfterOutboxInsert() throws Exception {
		givenRunningRecords(records(users(1, 20), 1.0, 1));
		runJob(MONTH);
		Snapshot before = snapshot();
		assertThat(before.outbox()).hasSize(20);

		// 발행 행을 갱신하려는 순간(= outbox 삭제와 새 INSERT가 끝난 뒤) 실패시킨다. 새 사용자 30의 outbox 행이
		// 이미 보일 때만 실패하도록 해서, 실제로 INSERT 뒤에 실패했음을 보장한다
		installFailureAfterOutboxInsert(users(30, 30).iterator().next());
		givenRunningRecords(records(users(11, 30), 3.0, 1));

		Result result = runJob(MONTH);

		assertThat(result.status()).isEqualTo(BatchStatus.FAILED);
		assertThat(result.failure()).contains("FAIL_AFTER_OUTBOX_INSERT");
		// 리캡, 발행(상태·인원·갱신 시각), outbox(id·사용자) 모두 이전 그대로다
		assertThat(snapshot()).isEqualTo(before);
	}

	@Test
	@DisplayName("처음 계산하는 달이 outbox를 만든 뒤 실패하면 발행 행도 outbox도 리캡도 하나도 남지 않는다")
	void leavesNothingWhenFirstRunFails() throws Exception {
		installFailureAfterOutboxInsert(users(20, 20).iterator().next());
		givenRunningRecords(records(users(1, 20), 1.0, 1));

		assertThat(runJob(MONTH).status()).isEqualTo(BatchStatus.FAILED);

		assertThat(count("p_recap")).isZero();
		assertThat(count("p_recap_publication")).isZero();
		assertThat(count("p_recap_delivery_outbox")).isZero();
	}

	@Test
	@DisplayName("트랜잭션 없이 호출하면 실패하고 아무것도 만들지 않는다 (호출한 쪽의 트랜잭션 안에서만 실행된다)")
	void writerFailsOutsideTransaction() {
		assertThatThrownBy(() -> recapPublicationWriter.lockForRecalculation(MONTH))
			.isInstanceOf(IllegalTransactionStateException.class);
		assertThatThrownBy(() -> recapPublicationWriter.replaceOutbox(MONTH))
			.isInstanceOf(IllegalTransactionStateException.class);
		assertThat(count("p_recap_publication")).isZero();

		// 같은 메서드가 트랜잭션 안에서는 동작한다 (위 실패가 다른 이유가 아님을 확인하는 대조군)
		new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
			recapPublicationWriter.lockForRecalculation(MONTH);
			assertThat(recapPublicationWriter.replaceOutbox(MONTH)).isZero();
		});
		assertThat(count("p_recap_publication")).isEqualTo(1);
	}

	/** 사용자 id는 번호로 고정한다. 같은 사용자가 여러 실행에 나와야 "교체"를 확인할 수 있다 */
	private static Set<UUID> users(int fromInclusive, int toInclusive) {
		return IntStream.rangeClosed(fromInclusive, toInclusive)
			.mapToObj(i -> new UUID(0, i)).collect(Collectors.toSet());
	}

	/** 사용자마다 기록 perUserMax건까지(사용자 번호에 따라 1 ~ perUserMax건). scale로 이전 결과와 다른 값을 만든다 */
	private List<GetRunningRecordAppResponseDto> records(Set<UUID> users, double scale, int perUserMax) {
		List<GetRunningRecordAppResponseDto> records = new ArrayList<>();
		int seq = 0;
		for (UUID user : users) {
			int n = 1 + (int)(user.getLeastSignificantBits() % perUserMax);
			for (int k = 0; k < n; k++) {
				records.add(GetRunningRecordAppResponseDto.builder()
					.id(UUID.randomUUID())
					.userId(user)
					.distance((3 + (seq % 37) * 0.5) * scale)
					.pace(4.0 + (seq % 23) * 0.25)
					.duration(Duration.ofMinutes(30))
					.createdAt(LocalDateTime.parse("2025-03-01T07:00").plusSeconds(seq))
					.build());
				seq++;
			}
		}
		return records;
	}

	private void givenRunningRecords(List<GetRunningRecordAppResponseDto> records) {
		List<GetRunningRecordAppResponseDto> sorted = records.stream()
			.sorted(java.util.Comparator.comparing(GetRunningRecordAppResponseDto::createdAt)).toList();
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt()))
			.thenAnswer(invocation -> {
				LocalDateTime lastCreatedAt = invocation.getArgument(2);
				// 이미 읽은 기록 다음부터 500건씩 준다
				List<GetRunningRecordAppResponseDto> remaining = sorted.stream()
					.filter(r -> lastCreatedAt == null || r.createdAt().isAfter(lastCreatedAt))
					.toList();
				return new RunningRecordPage(new ArrayList<>(remaining.stream().limit(500).toList()),
					remaining.size() <= 500);
			});
	}

	/**
	 * 작업을 끝까지 실행한다. JobExecution을 그대로 돌려주면 안 된다: @SpringBatchTest의 리스너가 테스트 클래스에서
	 * "JobExecution을 돌려주는 메서드"를 찾아 인자 없이 부르기 때문이다.
	 */
	private Result runJob(String month) throws Exception {
		JobExecution execution = jobLauncherTestUtils.launchJob(new JobParametersBuilder()
			.addString("targetMonth", month)
			.addLong("time", System.nanoTime())
			.toJobParameters());
		return new Result(execution.getStatus(),
			execution.getAllFailureExceptions() + " " + execution.getExitStatus().getExitDescription());
	}

	private record Result(BatchStatus status, String failure) {
	}

	/**
	 * 발행 행이 UPDATE될 때, 그 발행의 outbox에 userId 행이 이미 있으면 예외를 던지는 트리거를 건다.
	 * 계산 배치는 outbox를 지우고 만든 다음에야 발행 행을 갱신하므로, 이 예외는 outbox INSERT가 끝난 뒤에 난다.
	 */
	private void installFailureAfterOutboxInsert(UUID userId) {
		jdbcTemplate.execute("""
			create function fail_after_outbox_insert() returns trigger as $$
			begin
				if exists (select 1 from p_recap_delivery_outbox where publication_id = new.id and user_id = '%s') then
					raise exception 'FAIL_AFTER_OUTBOX_INSERT';
				end if;
				return new;
			end $$ language plpgsql""".formatted(userId));
		jdbcTemplate.execute(
			"create trigger fail_trigger before update on p_recap_publication for each row "
				+ "execute function fail_after_outbox_insert()");
	}

	private int count(String table) {
		return jdbcTemplate.queryForObject("select count(*) from " + table, Integer.class);
	}

	private Map<String, Object> publication(String month) {
		return jdbcTemplate.queryForMap("select * from p_recap_publication where target_month = ?", month);
	}

	private Set<UUID> outboxUsers(String month) {
		return jdbcTemplate.queryForList("""
			select o.user_id from p_recap_delivery_outbox o join p_recap_publication p on p.id = o.publication_id
			where p.target_month = ?""", UUID.class, month).stream().collect(Collectors.toSet());
	}

	private Set<Long> outboxIds(String month) {
		return jdbcTemplate.queryForList("""
			select o.id from p_recap_delivery_outbox o join p_recap_publication p on p.id = o.publication_id
			where p.target_month = ?""", Long.class, month).stream().collect(Collectors.toSet());
	}

	/** 세 테이블의 전체 내용. 롤백됐는지 "이전과 똑같은가"로 확인한다 */
	private Snapshot snapshot() {
		return new Snapshot(
			jdbcTemplate.queryForList("select user_id, name, statistics, average_statistics, user_percentile "
				+ "from p_recap order by user_id, name"),
			jdbcTemplate.queryForList("select * from p_recap_publication order by id"),
			jdbcTemplate.queryForList("select * from p_recap_delivery_outbox order by id"));
	}

	private record Snapshot(List<Map<String, Object>> recaps, List<Map<String, Object>> publications,
							List<Map<String, Object>> outbox) {
	}
}
