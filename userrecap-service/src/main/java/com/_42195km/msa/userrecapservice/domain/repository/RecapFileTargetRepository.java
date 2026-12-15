package com._42195km.msa.userrecapservice.domain.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 파일 배치가 "파일을 올려야 할 사용자(outbox 행)"를 찾고 올린 뒤 표시하는 포트.
 * 다음 대상 읽기(findPendingTargets)와 표시(markFilesUploaded)는 호출한 쪽이 연 트랜잭션 안에서만 실행된다(없으면 예외).
 * 워커가 S3 업로드 동안 DB 연결을 붙잡지 않도록, 호출하는 쪽이 읽기와 표시를 각각 짧은 트랜잭션으로 감싸기 때문이다.
 */
public interface RecapFileTargetRepository {

	/** 아직 파일을 올리지 않은 outbox 행의 id 범위. 올릴 행이 없으면 비어 있다 */
	Optional<IdRange> findPendingIdRange(long publicationId);

	/** 아직 파일을 올리지 않은 outbox 행 수 */
	long countPending(long publicationId);

	/**
	 * 한 구간(afterId 초과, maxId 이하)에서 아직 파일을 올리지 않은 행을 id 순서대로 최대 limit건 읽는다(키셋 페이징).
	 * 호출하는 쪽은 읽은 마지막 id를 다음 afterId로 넘긴다. 오프셋 방식이면 안 되는 이유: 읽는 조건에 file_uploaded_at이
	 * 비어 있음이 들어 있고 표시가 이 집합을 줄이므로, "앞에서 N건 건너뛰기"는 행을 건너뛴다. 키셋은 마지막 id보다 큰 것만 본다.
	 */
	List<PendingTarget> findPendingTargets(long publicationId, long afterId, long maxId, int limit);

	/**
	 * 주어진 outbox 행들에 파일을 올린 시각을 한 문장으로 기록한다.
	 *
	 * @return 실제로 바뀐 행 수. 그 사이 재계산이 outbox를 지웠다면 요청한 수보다 적다
	 */
	int markFilesUploaded(Collection<Long> outboxIds, LocalDateTime now);

	/** 파일을 올려야 할 outbox 행 하나. id는 올린 뒤 표시할 행, userId는 어떤 사용자의 리캡을 읽을지 가리킨다 */
	record PendingTarget(long id, UUID userId) {
	}

	/** 양 끝을 포함하는 id 범위 */
	record IdRange(long min, long max) {
	}
}
