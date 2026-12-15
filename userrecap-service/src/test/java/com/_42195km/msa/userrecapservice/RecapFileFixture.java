package com._42195km.msa.userrecapservice;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 파일 배치 테스트가 쓰는 데이터를 DB에 직접 만든다. 계산 배치(recapJob)를 돌리지 않고 SQL 한 번으로 만들어
 * 사용자 수천 명도 빠르게 준비한다. 계산 배치가 이 데이터를 어떻게 만드는지는 RecapPublicationTest가 확인한다.
 */
final class RecapFileFixture {

	private final JdbcTemplate jdbc;

	RecapFileFixture(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 사용자 번호 i의 id. 0000...000i 로 고정해서 테스트가 누구인지 알 수 있다. calculated()의 SQL이 만드는 값과 같아야 한다:
	 * 마지막 12자리가 i의 10진수 표기다(new UUID(0, i)는 16진수로 읽혀 i가 10 이상이면 달라진다)
	 */
	static UUID user(int i) {
		return UUID.fromString("00000000-0000-0000-0000-" + String.format("%012d", i));
	}

	/** i번 사용자의 누적 거리(km). 사용자마다 다른 값이라 파일 내용으로 누구 것인지 확인할 수 있다 */
	static String distanceText(int i) {
		return String.format(java.util.Locale.KOREA, "%,.1f km", i * 1.5);
	}

	/** i번 사용자의 평균 페이스. 분 단위 소수 4 + i/100을 "M분 SS초/km"로 */
	static String paceText(int i) {
		long seconds = Math.round((4 + i / 100.0) * 60);
		return String.format(java.util.Locale.KOREA, "%d분 %02d초/km", seconds / 60, seconds % 60);
	}

	void clearAll() {
		jdbc.update("delete from p_recap_link");
		jdbc.update("delete from p_recap_delivery_outbox");
		jdbc.update("delete from p_recap_publication");
		jdbc.update("delete from p_recap");
	}

	/**
	 * 한 달의 계산 결과를 만든다: 사용자 1..n의 리캡(통계 2종), 발행(주어진 상태), 사용자마다 PENDING outbox 한 행.
	 * 거리는 i x 1.5, 페이스는 4 + i/100(분/km), 거리 백분율은 사용자 번호가 클수록 좋다.
	 *
	 * @return 발행 id
	 */
	long calculated(String month, int users, String publicationStatus) {
		jdbc.update("""
			insert into p_recap (id, user_id, target_month, name, statistics, average_statistics, user_percentile,
				created_at, is_deleted)
			select gen_random_uuid(),
				('00000000-0000-0000-0000-' || lpad(i::text, 12, '0'))::uuid,
				?, '누적 거리', i * 1.5, ? * 0.75, (? - i) * 100.0 / ?, now(), false
			from generate_series(1, ?) i
			""", month, users, users, users, users);
		jdbc.update("""
			insert into p_recap (id, user_id, target_month, name, statistics, average_statistics, user_percentile,
				created_at, is_deleted)
			select gen_random_uuid(),
				('00000000-0000-0000-0000-' || lpad(i::text, 12, '0'))::uuid,
				?, '평균 페이스', 4 + i / 100.0, 5.5, (i - 1) * 100.0 / ?, now(), false
			from generate_series(1, ?) i
			""", month, users, users);
		jdbc.update("""
			insert into p_recap_publication (target_month, status, recipient_count, created_at, updated_at)
			values (?, ?, ?, now(), now())
			""", month, publicationStatus, users);
		long publicationId = publicationId(month);
		insertOutbox(publicationId, month);
		return publicationId;
	}

	/** 그 달에 리캡이 있는 사용자마다 PENDING 행을 만든다(계산 배치의 replaceOutbox와 같은 SQL 모양) */
	void insertOutbox(long publicationId, String month) {
		jdbc.update("""
			insert into p_recap_delivery_outbox (publication_id, user_id, status, attempt_count, created_at, updated_at)
			select ?, u.user_id, 'PENDING', 0, now(), now()
			from (select distinct user_id from p_recap where target_month = ?) u
			""", publicationId, month);
	}

	/** 재계산이 outbox를 지우고 새로 만드는 것과 같은 효과(새 행은 id가 모두 새것이고 파일 미표시)를 내고 발행을 CALCULATED로 되돌린다 */
	void simulateRecalculation(long publicationId, String month) {
		jdbc.update("delete from p_recap_delivery_outbox where publication_id = ?", publicationId);
		insertOutbox(publicationId, month);
		jdbc.update("update p_recap_publication set status = 'CALCULATED', updated_at = now() where id = ?",
			publicationId);
	}

	long publicationId(String month) {
		return jdbc.queryForObject("select id from p_recap_publication where target_month = ?", Long.class, month);
	}

	String publicationStatus(String month) {
		return jdbc.queryForObject("select status from p_recap_publication where target_month = ?", String.class,
			month);
	}

	int outboxCount(long publicationId) {
		return jdbc.queryForObject("select count(*) from p_recap_delivery_outbox where publication_id = ?",
			Integer.class, publicationId);
	}

	int markedCount(long publicationId) {
		return jdbc.queryForObject("""
			select count(*) from p_recap_delivery_outbox where publication_id = ? and file_uploaded_at is not null
			""", Integer.class, publicationId);
	}

	int pendingCount(long publicationId) {
		return outboxCount(publicationId) - markedCount(publicationId);
	}
}
