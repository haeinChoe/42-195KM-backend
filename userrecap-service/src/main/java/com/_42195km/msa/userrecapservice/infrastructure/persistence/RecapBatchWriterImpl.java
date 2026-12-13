package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.repository.RecapBatchWriter;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** RecapBatchWriter의 JPA 구현 */
@Component
public class RecapBatchWriterImpl implements RecapBatchWriter {

	@PersistenceContext
	private EntityManager entityManager;

	/**
	 * flush 간격은 Hibernate의 JDBC 배치 크기와 같은 설정을 읽는다. 둘이 다르면 배치가 덜 찬 채로 나가거나 필요 이상으로 쌓인다.
	 * 설정이 없으면 배치 없이 한 줄씩 저장하게 되므로, 조용히 느려지지 않도록 기동 시 실패시킨다.
	 */
	private final int batchSize;

	public RecapBatchWriterImpl(@Value("${spring.jpa.properties.hibernate.jdbc.batch_size}") int batchSize) {
		this.batchSize = batchSize;
	}

	/** 반드시 호출한 쪽의 트랜잭션 안에서만 실행한다. 여기서 새 트랜잭션을 열면 "한 트랜잭션으로 교체" 원칙이 깨진다 */
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void saveAllInBatches(List<Recap> recaps) {
		int count = 0;
		for (Recap recap : recaps) {
			entityManager.persist(recap);
			if (++count % batchSize == 0) {
				entityManager.flush();
				entityManager.clear();
			}
		}
		entityManager.flush();
		entityManager.clear();
	}
}
