package com._42195km.msa.userrecapservice.domain.repository;

import java.util.List;

import com._42195km.msa.userrecapservice.domain.model.Recap;

/** 리캡을 대량으로 저장하는 포트. 호출하는 쪽의 트랜잭션 안에서 실행된다. */
public interface RecapBatchWriter {

	/**
	 * 리캡을 JDBC 배치 크기 단위로 나눠 저장한다. 저장하는 도중에 DB로 보내고(flush) 영속성 컨텍스트를 비워서(clear)
	 * 수십만 건을 저장해도 엔티티가 메모리에 쌓이지 않게 한다.
	 * flush는 트랜잭션을 끝내지 않는다. 호출한 트랜잭션이 롤백되면 이미 DB로 보낸 행도 함께 사라진다.
	 */
	void saveAllInBatches(List<Recap> recaps);
}
