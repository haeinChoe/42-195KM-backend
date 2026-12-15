package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.util.HashMap;
import java.util.Map;

import org.springframework.batch.core.partition.support.Partitioner;
import org.springframework.batch.item.ExecutionContext;

import com._42195km.msa.userrecapservice.domain.repository.RecapFileTargetRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * 파일을 올릴 outbox를 id 구간으로 나눠 워커마다 한 구간씩 맡긴다.
 *
 * <p>outbox의 id는 순차 BIGINT이고 한 발행의 행은 한 번의 INSERT ... SELECT로 만들어져 id가 거의 연속이다.
 * 그래서 최솟값과 최댓값만 알면 구간을 균등하게 자를 수 있다(행 수를 세거나 행을 읽어 나눌 필요가 없다).
 * 구간이 서로 겹치지 않으므로 워커끼리 같은 행을 읽거나 같은 행을 갱신하며 부딪힐 일이 없다.
 * 이것이 Spring Batch 레퍼런스(Scaling and Parallel Processing &gt; Partitioning)의 "데이터를 키 범위로 나누는" 전형적인 방식이다.</p>
 *
 * <p>아직 올리지 않은 행(file_uploaded_at이 비어 있는 행)만으로 범위를 잡는다. 실패한 작업을 다시 돌릴 때
 * 이미 끝난 앞쪽 행을 건너뛰고 남은 구간만 균등하게 나누기 위해서다. 구간 안에 이미 올린 행이 섞여 있어도 읽기 쿼리가
 * 걸러내므로 괜찮다.</p>
 */
@Slf4j
public class RecapFilePartitioner implements Partitioner {

	static final String MIN_ID = "minId";
	static final String MAX_ID = "maxId";

	private final long publicationId;
	private final RecapFileTargetRepository fileTargetRepository;

	public RecapFilePartitioner(long publicationId, RecapFileTargetRepository fileTargetRepository) {
		this.publicationId = publicationId;
		this.fileTargetRepository = fileTargetRepository;
	}

	@Override
	public Map<String, ExecutionContext> partition(int gridSize) {
		Map<String, ExecutionContext> partitions = new HashMap<>();
		var range = fileTargetRepository.findPendingIdRange(publicationId);
		if (range.isEmpty()) {
			// 올릴 행이 없다(이미 모두 올렸거나 outbox가 비었다). 파티션이 없으면 이 단계는 아무것도 하지 않고 끝난다
			log.info("파일을 올릴 outbox 행이 없어 파티션을 만들지 않습니다: publicationId={}", publicationId);
			return partitions;
		}
		long min = range.get().min();
		long max = range.get().max();
		// 올림 나눗셈: 구간 길이 x gridSize가 전체를 덮는다
		long size = (max - min) / gridSize + 1;
		for (int i = 0; i < gridSize; i++) {
			long from = min + i * size;
			if (from > max) {
				break; // 행이 gridSize보다 적으면 남는 파티션은 만들지 않는다
			}
			long to = Math.min(from + size - 1, max);
			ExecutionContext context = new ExecutionContext();
			context.putLong(MIN_ID, from);
			context.putLong(MAX_ID, to);
			partitions.put("partition" + i, context);
		}
		log.info("outbox를 {}개 구간으로 나눴습니다: publicationId={}, idRange=[{}, {}], 구간 길이={}",
			partitions.size(), publicationId, min, max, size);
		return partitions;
	}
}
