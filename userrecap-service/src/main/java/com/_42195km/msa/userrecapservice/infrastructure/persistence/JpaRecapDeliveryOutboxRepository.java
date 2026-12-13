package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com._42195km.msa.userrecapservice.domain.model.RecapDeliveryOutbox;

/** outbox를 건건이 다루지 않고 SQL 한 문장으로 지우고 만든다. RecapPublicationWriterImpl만 쓴다 */
interface JpaRecapDeliveryOutboxRepository extends JpaRepository<RecapDeliveryOutbox, Long> {

	@Modifying(flushAutomatically = true)
	@Query(nativeQuery = true, value = "delete from p_recap_delivery_outbox where publication_id = :publicationId")
	int deleteAllByPublicationId(@Param("publicationId") Long publicationId);

	/**
	 * 그 달에 리캡이 있는 사용자마다 한 행을 DB 안에서 만든다. 사용자는 수만 명이고 사용자마다 리캡이 여러 행이라
	 * DISTINCT로 한 사람을 한 번만 뽑는다. 엔티티로 읽어 오면 수만 개가 메모리에 올라오고 한 줄씩 INSERT하게 된다.
	 * 이 안의 컬럼 목록은 RecapDeliveryOutbox의 NOT NULL 컬럼과 같아야 한다(나머지는 NULL 또는 기본값).
	 */
	@Modifying(flushAutomatically = true)
	@Query(nativeQuery = true, value = """
		insert into p_recap_delivery_outbox
			(publication_id, user_id, status, attempt_count, created_at, updated_at)
		select :publicationId, u.user_id, :status, 0, :now, :now
		from (select distinct user_id from p_recap where target_month = :targetMonth) u
		""")
	int insertForUsersWithRecap(@Param("publicationId") Long publicationId, @Param("targetMonth") String targetMonth,
		@Param("status") String status, @Param("now") LocalDateTime now);
}
