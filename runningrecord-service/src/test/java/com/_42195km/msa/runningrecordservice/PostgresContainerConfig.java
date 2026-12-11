package com._42195km.msa.runningrecordservice;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;

/** 테스트용 PostgreSQL 컨테이너. @ServiceConnection이 컨테이너의 접속 정보를 datasource에 연결한다. */
@TestConfiguration(proxyBeanMethods = false)
class PostgresContainerConfig {

	@Bean
	@ServiceConnection
	PostgreSQLContainer<?> postgres() {
		return new PostgreSQLContainer<>("postgres:16-alpine")
			// 운영(RDS 파라미터 그룹)과 같은 서울 시간대(timezone). 기본 명령(-c fsync=off)에 시간대 설정을 더한다
			.withCommand("postgres", "-c", "fsync=off", "-c", "timezone=Asia/Seoul", "-c", "log_timezone=Asia/Seoul");
	}
}
