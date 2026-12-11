package com._42195km.msa.common.config;

import org.hibernate.cfg.AvailableSettings;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 모든 JPA 서비스의 Hibernate JDBC 시간대를 서울로 고정한다.
 * (각 서비스의 application 설정에 spring.jpa.properties.hibernate.jdbc.time_zone을 따로 쓰는 것과 같은 효과이고,
 * 서비스가 10개이고 설정 형식도 yml/properties로 섞여 있어서 공통 모듈에서 한 번에 설정한다.)
 *
 * <p>효과: LocalDateTime을 timestamp 컬럼에 쓰고 읽을 때 Hibernate가 시점을 이 시간대의 벽시계 값으로 바꾼다.
 * 서비스 JVM도 Asia/Seoul이므로 값은 바뀌지 않는다(설정이 없는 것과 같은 동작). JVM 시간대가 실수로 달라져도
 * Hibernate가 쓰는 컬럼 값은 서울 시각으로 유지하는 안전장치이다. 읽을 때는 같은 시점을 JVM 시간대의
 * LocalDateTime으로 되돌려 주므로 코드에서 보이는 값은 그대로이다.</p>
 */
@Configuration
public class HibernateTimeZoneConfig {

	static final String SEOUL = "Asia/Seoul";

	@Bean
	HibernatePropertiesCustomizer hibernateJdbcTimeZoneCustomizer() {
		return properties -> properties.put(AvailableSettings.JDBC_TIME_ZONE, SEOUL);
	}
}
