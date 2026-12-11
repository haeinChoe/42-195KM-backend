package com._42195km.msa.runningrecordservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.jdbc.core.JdbcTemplate;

import com._42195km.msa.runningrecordservice.domain.model.RunningRecord;
import com._42195km.msa.runningrecordservice.infrastructure.persistence.RunningRecordJpaRepository;

/** 월간 리캡 배치가 쓰는 커서 조회를 실제 PostgreSQL에서 확인한다. */
@DataJpaTest
@Import(PostgresContainerConfig.class)
class RunningRecordCursorQueryTest {

	private static final LocalDateTime START = LocalDateTime.of(2025, 3, 1, 0, 0);
	private static final LocalDateTime END = LocalDateTime.of(2025, 4, 1, 0, 0);

	@Autowired
	private RunningRecordJpaRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	@DisplayName("같은 시각의 기록이 나눠 읽는 경계에 걸쳐도, 모든 기록을 정확히 한 번씩 읽는다")
	void readsEveryRecordOnceEvenWithSameCreatedAt() {
		// 마이크로초까지 같은 기록 5건. 2건씩 읽으면 경계가 같은 시각 사이에 생긴다
		LocalDateTime sameTime = LocalDateTime.of(2025, 3, 10, 7, 0, 0, 123_456_000);
		List<UUID> expected = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			expected.add(insert(sameTime));
		}
		expected.add(insert(sameTime.minusNanos(1_000)));
		expected.add(insert(sameTime.plusNanos(1_000)));

		List<UUID> read = readAll(2, () -> {
		});

		assertThat(read).containsExactlyInAnyOrderElementsOf(expected);
	}

	@Test
	@DisplayName("읽는 도중에 이미 읽은 기록이 삭제돼도, 남은 기록을 빠뜨리지 않는다")
	void doesNotSkipWhenReadRecordsAreDeleted() {
		List<UUID> expected = new ArrayList<>();
		for (int day = 1; day <= 6; day++) {
			expected.add(insert(START.plusDays(day)));
		}

		// 첫 2건을 읽은 직후에 그 2건을 삭제한다
		List<UUID> read = readAll(2, () -> {
			softDelete(expected.get(0));
			softDelete(expected.get(1));
		});

		assertThat(read).containsExactlyElementsOf(expected);
	}

	@Test
	@DisplayName("시작 시각은 포함하고, 종료 시각과 삭제된 기록은 제외한다")
	void appliesPeriodAndSoftDelete() {
		insert(START.minusNanos(1_000));
		UUID atStart = insert(START);
		UUID lastMoment = insert(END.minusNanos(1_000));
		insert(END);
		softDelete(insert(START.plusDays(1)));

		List<UUID> read = readAll(10, () -> {
		});

		assertThat(read).containsExactly(atStart, lastMoment);
	}

	/** API를 호출하는 배치처럼, 마지막으로 받은 기록을 커서 삼아 끝까지 읽는다 */
	private List<UUID> readAll(int size, Runnable afterFirstRequest) {
		List<UUID> ids = new ArrayList<>();
		LocalDateTime lastCreatedAt = START;
		UUID lastId = new UUID(0L, 0L);
		Slice<RunningRecord> slice;
		boolean firstRequest = true;
		do {
			slice = repository.findAfterCursor(END, lastCreatedAt, lastId, PageRequest.ofSize(size));
			for (RunningRecord record : slice) {
				ids.add(record.getId());
				lastCreatedAt = record.getCreatedAt();
				lastId = record.getId();
			}
			if (firstRequest) {
				afterFirstRequest.run();
				firstRequest = false;
			}
		} while (slice.hasNext());
		return ids;
	}

	/** created_at을 원하는 값으로 넣기 위해 SQL로 직접 저장한다 */
	private UUID insert(LocalDateTime createdAt) {
		UUID id = UUID.randomUUID();
		jdbcTemplate.update(
			"insert into p_running_record (id, user_id, distance, pace, timer, created_at, is_deleted) "
				+ "values (?, ?, 1.0, 6.0, 0, ?, false)",
			id, UUID.randomUUID(), createdAt);
		return id;
	}

	private void softDelete(UUID id) {
		jdbcTemplate.update("update p_running_record set is_deleted = true where id = ?", id);
	}
}
