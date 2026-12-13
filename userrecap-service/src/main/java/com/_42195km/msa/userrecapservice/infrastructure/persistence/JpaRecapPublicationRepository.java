package com._42195km.msa.userrecapservice.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com._42195km.msa.userrecapservice.domain.model.RecapPublication;
import com._42195km.msa.userrecapservice.domain.repository.RecapPublicationRepository;

import jakarta.persistence.LockModeType;

public interface JpaRecapPublicationRepository extends JpaRepository<RecapPublication, Long>,
	RecapPublicationRepository {

	@Override
	Optional<RecapPublication> findByTargetMonth(String targetMonth);

	/** SELECT ... FOR UPDATE. 같은 행을 잠그려는 다른 트랜잭션은 이 트랜잭션이 끝날 때까지 기다린다 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select p from RecapPublication p where p.targetMonth = :targetMonth")
	Optional<RecapPublication> findByTargetMonthForUpdate(@Param("targetMonth") String targetMonth);

	/**
	 * 행이 없을 때만 만든다. "조회해서 없으면 저장"은 두 트랜잭션이 동시에 없다고 보면 한쪽이 유니크 제약 오류로 죽지만,
	 * ON CONFLICT DO NOTHING은 먼저 넣은 쪽이 끝나기를 기다렸다가 조용히 넘어간다. 그 뒤에 FOR UPDATE로 잠근다.
	 */
	@Modifying(flushAutomatically = true)
	@Query(nativeQuery = true, value = """
		insert into p_recap_publication (target_month, status, recipient_count, created_at, updated_at)
		values (:targetMonth, :status, 0, :now, :now)
		on conflict (target_month) do nothing
		""")
	int insertIfAbsent(@Param("targetMonth") String targetMonth, @Param("status") String status,
		@Param("now") LocalDateTime now);
}
