package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com._42195km.msa.userrecapservice.application.service.RecapLinkService;
import com._42195km.msa.userrecapservice.application.service.RecapLinkService.LinkIssueTarget;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.domain.model.RecapDeliveryOutbox;
import com._42195km.msa.userrecapservice.domain.model.RecapLink;
import com._42195km.msa.userrecapservice.domain.model.RecapLinkToken;
import com._42195km.msa.userrecapservice.domain.repository.RecapLinkRepository;

import jakarta.persistence.EntityManager;

/**
 * RecapLink가 Persistable을 구현해 save/saveAll 시 merge 사전 SELECT 없이 persist + JDBC 배치 INSERT로 동작하는지 검증한다.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, RecapLinkBatchInsertTest.StatementCounterConfig.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapLinkBatchInsertTest {

	private static final String MONTH = "2026-12";
	private static final int CHUNK_SIZE = 100;

	private static final AtomicInteger LINK_SELECT_CALLS = new AtomicInteger();
	private static final AtomicInteger LINK_INSERT_CALLS = new AtomicInteger();

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private RecapLinkService recapLinkService;

	@Autowired
	private RecapLinkRepository linkRepository;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	private RecapFileFixture fixture;

	@BeforeEach
	void clean() {
		fixture = new RecapFileFixture(jdbcTemplate);
		fixture.clearAll();
		LINK_SELECT_CALLS.set(0);
		LINK_INSERT_CALLS.set(0);
	}

	@Test
	@DisplayName("issueBatch(100건)는 p_recap_link 사전 SELECT 0회, 단일 JDBC 배치 INSERT 1회로 저장한다")
	void issueBatchInsertsWithoutMergeSelectAndInSingleBatch() {
		long pubId = fixture.calculated(MONTH, CHUNK_SIZE, "FILES_READY");
		List<LinkIssueTarget> targets = jdbcTemplate.query(
			"select id, user_id from p_recap_delivery_outbox where publication_id = ? order by id",
			(rs, rowNum) -> new LinkIssueTarget(rs.getLong("id"), rs.getObject("user_id", UUID.class)),
			pubId);
		assertThat(targets).hasSize(CHUNK_SIZE);

		LINK_SELECT_CALLS.set(0);
		LINK_INSERT_CALLS.set(0);

		Map<Long, String> tokens = recapLinkService.issueBatch(targets, MONTH);

		assertThat(tokens).hasSize(CHUNK_SIZE);
		assertThat(LINK_SELECT_CALLS.get()).isZero();
		assertThat(LINK_INSERT_CALLS.get()).isEqualTo(1);
		assertThat(jdbcTemplate.queryForObject("select count(*) from p_recap_link", Integer.class))
			.isEqualTo(CHUNK_SIZE);
	}

	@Test
	@DisplayName("issue 단건 발급도 사전 SELECT 없이 INSERT 1회로 저장한다")
	void issueSingleInsertsWithoutMergeSelect() {
		long pubId = fixture.calculated(MONTH, 1, "FILES_READY");
		long outboxId = jdbcTemplate.queryForObject(
			"select id from p_recap_delivery_outbox where publication_id = ?", Long.class, pubId);
		RecapDeliveryOutbox outbox = entityManager.find(RecapDeliveryOutbox.class, outboxId);

		LINK_SELECT_CALLS.set(0);
		LINK_INSERT_CALLS.set(0);

		String rawToken = recapLinkService.issue(outbox, MONTH);

		assertThat(rawToken).isNotBlank();
		assertThat(LINK_SELECT_CALLS.get()).isZero();
		assertThat(LINK_INSERT_CALLS.get()).isEqualTo(1);
	}

	@Test
	@DisplayName("DB에서 다시 조회한 RecapLink는 @PostLoad로 isNew() == false가 된다")
	void loadedEntityHasIsNewFalse() {
		long pubId = fixture.calculated(MONTH, 1, "FILES_READY");
		long outboxId = jdbcTemplate.queryForObject(
			"select id from p_recap_delivery_outbox where publication_id = ?", Long.class, pubId);
		RecapDeliveryOutbox outbox = entityManager.find(RecapDeliveryOutbox.class, outboxId);

		String rawToken = recapLinkService.issue(outbox, MONTH);
		RecapLink loaded = linkRepository.findByTokenHash(RecapLinkToken.sha256Hex(rawToken)).orElseThrow();

		assertThat(loaded.isNew()).isFalse();
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class StatementCounterConfig {

		@Bean
		static BeanPostProcessor linkSqlCountingDataSource() {
			return new BeanPostProcessor() {
				@Override
				public Object postProcessAfterInitialization(Object bean, String beanName) {
					if (!(bean instanceof DataSource dataSource) || bean instanceof CountingMarker) {
						return bean;
					}
					return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
						new Class<?>[] {DataSource.class, CountingMarker.class}, (proxy, method, args) -> {
							Object result = invoke(dataSource, method, args);
							return method.getName().equals("getConnection") ? wrapConnection((Connection)result) : result;
						});
				}
			};
		}

		private static Connection wrapConnection(Connection connection) {
			return (Connection)java.lang.reflect.Proxy.newProxyInstance(StatementCounterConfig.class.getClassLoader(),
				new Class<?>[] {Connection.class}, (proxy, method, args) -> {
					Object result = invoke(connection, method, args);
					if (method.getName().equals("prepareStatement") && args[0] instanceof String sql) {
						String lower = sql.toLowerCase();
						if (lower.startsWith("insert into p_recap_link")) {
							return wrapStatement((PreparedStatement)result, LINK_INSERT_CALLS);
						}
						if (lower.contains("from p_recap_link")) {
							return wrapStatement((PreparedStatement)result, LINK_SELECT_CALLS);
						}
					}
					return result;
				});
		}

		private static PreparedStatement wrapStatement(PreparedStatement statement, AtomicInteger counter) {
			return (PreparedStatement)java.lang.reflect.Proxy.newProxyInstance(
				StatementCounterConfig.class.getClassLoader(), new Class<?>[] {PreparedStatement.class},
				(proxy, method, args) -> {
					String name = method.getName();
					if (name.equals("executeBatch") || name.equals("executeUpdate")
						|| name.equals("executeQuery") || name.equals("execute")) {
						counter.incrementAndGet();
					}
					return invoke(statement, method, args);
				});
		}

		private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
			try {
				return method.invoke(target, args);
			} catch (java.lang.reflect.InvocationTargetException e) {
				throw e.getCause();
			}
		}

		interface CountingMarker {
		}
	}
}
