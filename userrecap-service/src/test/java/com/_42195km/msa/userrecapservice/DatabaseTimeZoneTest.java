package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/** 애플리케이션이 쓰는 DB 연결의 시간대가 Asia/Seoul인지 확인한다. */
@SpringBootTest
@Import(PostgresContainerConfig.class)
class DatabaseTimeZoneTest {

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private PostgreSQLContainer<?> postgres;

	@Test
	@DisplayName("애플리케이션의 DB 세션은 Asia/Seoul이다 (PostgreSQL JDBC 드라이버가 JVM 시간대를 세션에 알린다)")
	void sessionTimeZoneIsSeoul() {
		assertThat(jdbcTemplate.queryForObject("select current_setting('TimeZone')", String.class))
			.isEqualTo("Asia/Seoul");
	}

	@Test
	@DisplayName("테스트용 PostgreSQL 서버의 기본 시간대도 Asia/Seoul이다 (psql 같은 JDBC 밖의 접속과 now() 기본값이 같아진다)")
	void serverDefaultTimeZoneIsSeoul() throws Exception {
		// JDBC 세션 값이 아니라, 드라이버를 거치지 않는 psql 접속이 보는 서버 기본값을 읽는다
		var result = postgres.execInContainer("psql", "-U", postgres.getUsername(), "-d", postgres.getDatabaseName(),
			"-tAc", "show timezone");
		assertThat(result.getStdout().trim()).isEqualTo("Asia/Seoul");
		assertThat(jdbcTemplate.queryForObject(
			"select setting from pg_settings where name = 'log_timezone'", String.class)).isEqualTo("Asia/Seoul");
	}
}
