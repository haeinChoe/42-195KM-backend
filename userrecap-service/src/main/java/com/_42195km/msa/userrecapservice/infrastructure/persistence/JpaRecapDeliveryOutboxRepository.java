package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com._42195km.msa.userrecapservice.domain.model.RecapDeliveryOutbox;

/**
 * outbox를 건건이 다루지 않고 SQL 한 문장으로 지우고 만들고(RecapPublicationWriterImpl), 파일 배치가 올린 행을 표시한다
 * (RecapFileTargetRepositoryImpl). 같은 패키지의 이 두 구현만 쓴다
 */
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

	/** 파일을 올려야 할 행(file_uploaded_at이 비어 있는 행)의 id 범위. 행이 없으면 두 값이 모두 null이다 */
	@Query(nativeQuery = true, value = """
		select min(id) as minId, max(id) as maxId
		from p_recap_delivery_outbox
		where publication_id = :publicationId and file_uploaded_at is null
		""")
	PendingIdRange findPendingIdRange(@Param("publicationId") Long publicationId);

	@Query(nativeQuery = true, value = """
		select count(*) from p_recap_delivery_outbox
		where publication_id = :publicationId and file_uploaded_at is null
		""")
	long countPending(@Param("publicationId") Long publicationId);

	/**
	 * 한 구간에서 올릴 행을 id 순으로 한 쪽 읽는다(키셋). 인덱스 (publication_id, id)로 id > :afterId 지점부터 읽기 시작해
	 * file_uploaded_at이 빈 행만 limit건 모으면 멈춘다.
	 */
	@Query(nativeQuery = true, value = """
		select id as id, user_id as userId from p_recap_delivery_outbox
		where publication_id = :publicationId and id > :afterId and id <= :maxId and file_uploaded_at is null
		order by id
		limit :limit
		""")
	List<PendingRow> findPendingRows(@Param("publicationId") Long publicationId, @Param("afterId") Long afterId,
		@Param("maxId") Long maxId, @Param("limit") int limit);

	/** 한 번에 올리는 묶음(배치)의 행을 SQL 한 문장으로 표시한다. updated_at은 네이티브 SQL이라 @UpdateTimestamp가 동작하지 않으므로 직접 쓴다 */
	@Modifying(flushAutomatically = true)
	@Query(nativeQuery = true, value = """
		update p_recap_delivery_outbox set file_uploaded_at = :now, updated_at = :now
		where id in (:ids)
		""")
	int markFilesUploaded(@Param("ids") Collection<Long> ids, @Param("now") LocalDateTime now);

	@Query(nativeQuery = true, value = """
		select min(id) as minId, max(id) as maxId
		from p_recap_delivery_outbox
		where publication_id = :publicationId and status in (:statuses)
		""")
	PendingIdRange findDeliverableIdRange(@Param("publicationId") Long publicationId,
		@Param("statuses") Collection<String> statuses);

	@Query(nativeQuery = true, value = """
		select id as id, user_id as userId, attempt_count as attemptCount
		from p_recap_delivery_outbox
		where publication_id = :publicationId and id > :afterId and id <= :maxId and status in (:statuses)
		order by id
		limit :limit
		""")
	List<DeliverableRow> findDeliverableRows(@Param("publicationId") Long publicationId,
		@Param("afterId") Long afterId, @Param("maxId") Long maxId,
		@Param("statuses") Collection<String> statuses, @Param("limit") int limit);

	@Query(nativeQuery = true, value = """
		select count(*) from p_recap_delivery_outbox
		where publication_id = :publicationId and status = :status
		""")
	long countByPublicationIdAndStatus(@Param("publicationId") Long publicationId, @Param("status") String status);

	interface PendingRow {
		Long getId();

		UUID getUserId();
	}

	interface DeliverableRow {
		Long getId();

		UUID getUserId();

		int getAttemptCount();
	}

	interface PendingIdRange {
		Long getMinId();

		Long getMaxId();
	}
}
