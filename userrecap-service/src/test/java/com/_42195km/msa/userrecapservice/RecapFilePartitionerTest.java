package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.item.ExecutionContext;

import com._42195km.msa.userrecapservice.domain.repository.RecapFileTargetRepository;
import com._42195km.msa.userrecapservice.infrastructure.job.batch.RecapFilePartitioner;

/** id 구간 나누기: 구간이 [min, max]를 빈틈과 겹침 없이 정확히 덮는지 확인한다. Spring 없이 돈다 */
class RecapFilePartitionerTest {

	@Test
	@DisplayName("여러 (min, max, grid) 조합에서 구간은 서로 겹치지 않고 [min, max]의 모든 id를 덮는다")
	void rangesCoverExactlyWithoutOverlap() {
		long[][] cases = {{1, 1000, 4}, {1, 7, 4}, {1, 1, 4}, {5, 5, 1}, {1, 100, 1}, {10, 13, 8}, {1001, 2000, 3},
			{1, 10, 3}, {7, 1_000_003, 7}};
		for (long[] c : cases) {
			long min = c[0], max = c[1];
			int grid = (int)c[2];
			Map<String, ExecutionContext> partitions = new RecapFilePartitioner(1L, fake(min, max)).partition(grid);

			assertThat(partitions.size()).as("case %s", java.util.Arrays.toString(c)).isBetween(1, grid);
			TreeSet<Long> starts = new TreeSet<>();
			long covered = 0;
			long previousEnd = min - 1;
			// 시작 id 순서로 보면 각 구간은 앞 구간 바로 다음에서 시작한다 (빈틈, 겹침 없음)
			java.util.List<ExecutionContext> sorted = partitions.values().stream()
				.sorted(java.util.Comparator.comparingLong(p -> p.getLong("minId"))).toList();
			for (ExecutionContext p : sorted) {
				long from = p.getLong("minId");
				long to = p.getLong("maxId");
				assertThat(from).as("case %s", java.util.Arrays.toString(c)).isEqualTo(previousEnd + 1);
				assertThat(to).isGreaterThanOrEqualTo(from).isLessThanOrEqualTo(max);
				assertThat(starts.add(from)).isTrue();
				covered += to - from + 1;
				previousEnd = to;
			}
			assertThat(previousEnd).isEqualTo(max);
			assertThat(covered).isEqualTo(max - min + 1);
		}
	}

	@Test
	@DisplayName("올릴 행이 없으면 파티션을 만들지 않는다")
	void noRowsNoPartitions() {
		RecapFileTargetRepository empty = new RecapFileTargetRepository() {
			@Override
			public Optional<IdRange> findPendingIdRange(long publicationId) {
				return Optional.empty();
			}

			@Override
			public long countPending(long publicationId) {
				return 0;
			}

			@Override
			public java.util.List<PendingTarget> findPendingTargets(long publicationId, long afterId, long maxId,
				int limit) {
				return java.util.List.of();
			}

			@Override
			public int markFilesUploaded(Collection<Long> outboxIds, LocalDateTime now) {
				return 0;
			}
		};
		assertThat(new RecapFilePartitioner(1L, empty).partition(4)).isEmpty();
	}

	private static RecapFileTargetRepository fake(long min, long max) {
		return new RecapFileTargetRepository() {
			@Override
			public Optional<IdRange> findPendingIdRange(long publicationId) {
				return Optional.of(new IdRange(min, max));
			}

			@Override
			public long countPending(long publicationId) {
				return max - min + 1;
			}

			@Override
			public java.util.List<PendingTarget> findPendingTargets(long publicationId, long afterId, long maxId,
				int limit) {
				return java.util.List.of();
			}

			@Override
			public int markFilesUploaded(Collection<Long> outboxIds, LocalDateTime now) {
				return outboxIds.size();
			}
		};
	}
}
