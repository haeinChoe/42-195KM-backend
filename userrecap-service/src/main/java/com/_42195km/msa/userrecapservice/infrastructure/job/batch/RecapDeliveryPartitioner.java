package com._42195km.msa.userrecapservice.infrastructure.job.batch;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.batch.core.partition.support.Partitioner;
import org.springframework.batch.item.ExecutionContext;

import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository;
import com._42195km.msa.userrecapservice.domain.repository.RecapDeliveryTargetRepository.IdRange;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 발송 대상 outbox 행의 BIGINT id 범위를 gridSize개 구간으로 나눈다 */
@Slf4j
@RequiredArgsConstructor
public class RecapDeliveryPartitioner implements Partitioner {

	private final long publicationId;
	private final boolean includeFailed;
	private final RecapDeliveryTargetRepository deliveryTargetRepository;

	@Override
	public Map<String, ExecutionContext> partition(int gridSize) {
		Optional<IdRange> range = deliveryTargetRepository.findDeliverableIdRange(publicationId, includeFailed);
		if (range.isEmpty()) {
			log.info("발송할 outbox 행이 없어 파티션을 만들지 않습니다: publicationId={}, includeFailed={}",
				publicationId, includeFailed);
			return Map.of();
		}

		long min = range.get().min();
		long max = range.get().max();
		long size = (max - min) / gridSize + 1;
		Map<String, ExecutionContext> partitions = new LinkedHashMap<>();
		for (int i = 0; i < gridSize; i++) {
			long start = min + i * size;
			if (start > max) {
				break;
			}
			long end = Math.min(max, start + size - 1);
			ExecutionContext context = new ExecutionContext();
			context.putLong("minId", start);
			context.putLong("maxId", end);
			partitions.put("partition" + i, context);
		}
		log.info("발송 대상 outbox를 {}개 구간으로 나눴습니다: publicationId={}, idRange=[{}, {}], 구간 길이={}",
			partitions.size(), publicationId, min, max, size);
		return partitions;
	}
}
