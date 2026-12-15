package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com._42195km.msa.userrecapservice.application.dto.client.GetRunningRecordAppResponseDto;
import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;

/**
 * 리캡 저장(recapSaveStep)을 JDBC 배치로 바꾼 뒤에도 결과가 같고, 한 트랜잭션 원칙이 지켜지는지 확인한다.
 * 저장 건수가 JDBC 배치 크기(500)를 여러 번 넘도록 사용자 1203명(= 2406행)으로 실행한다.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, RecapSaveTest.StatementCounterConfig.class})
@SpringBatchTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RecapSaveTest {

	private static final String MONTH = "2025-03";
	private static final String DISTANCE = "누적 거리";
	private static final String PACE = "평균 페이스";
	private static final int USERS = 1203;

	/** DB로 나간 INSERT 실행 횟수(executeUpdate 한 건 = 1, executeBatch 한 번 = 1). 배치가 켜져 있는지 확인하는 데 쓴다 */
	private static final AtomicInteger INSERT_CALLS = new AtomicInteger();

	@Autowired
	private JobLauncherTestUtils jobLauncherTestUtils;

	/** 잡이 둘(recapJob, recapFileJob)이라 JobLauncherTestUtils가 어느 잡을 돌릴지 스스로 정하지 못한다. 계산 잡을 지정한다 */
	@Autowired
	void selectRecapJob(JobLauncherTestUtils utils, @Qualifier("recapJob") Job recapJob) {
		utils.setJob(recapJob);
	}

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	@Test
	@DisplayName("저장된 행 수와 값(누적 거리, 평균 페이스, 평균, 순위)이 계산 결과와 같다")
	void savesExpectedRowsAndValues() throws Exception {
		List<GetRunningRecordAppResponseDto> records = records(1.0);
		givenRunningRecords(records);

		assertThat(runJob().getStatus()).isEqualTo(BatchStatus.COMPLETED);

		// 사용자 1203명 x 통계 2종. 사용자마다 기록이 1건이라 누적 거리 = 거리, 평균 페이스 = 페이스다
		assertThat(rowCount()).isEqualTo(USERS * 2);
		double averageDistance = records.stream().mapToDouble(GetRunningRecordAppResponseDto::distance).average().orElseThrow();
		double averagePace = records.stream().mapToDouble(GetRunningRecordAppResponseDto::pace).average().orElseThrow();
		for (GetRunningRecordAppResponseDto r : records) {
			// 거리는 클수록, 페이스는 작을수록 좋다. 순위 = 나보다 좋은 기록의 비율(%)
			long longer = records.stream().filter(o -> o.distance() > r.distance()).count();
			long faster = records.stream().filter(o -> o.pace() < r.pace()).count();
			assertRow(r.userId(), DISTANCE, r.distance(), averageDistance, longer * 100.0 / USERS);
			assertRow(r.userId(), PACE, r.pace(), averagePace, faster * 100.0 / USERS);
		}
	}

	@Test
	@DisplayName("같은 달을 다시 실행하면 행이 늘지 않고 새 값으로 교체된다")
	void rerunReplacesValuesWithoutDuplicates() throws Exception {
		givenRunningRecords(records(1.0));
		runJob();
		List<GetRunningRecordAppResponseDto> changed = records(2.0);
		givenRunningRecords(changed);

		assertThat(runJob().getStatus()).isEqualTo(BatchStatus.COMPLETED);

		assertThat(rowCount()).isEqualTo(USERS * 2);
		GetRunningRecordAppResponseDto first = changed.get(0);
		assertThat(statistics(first.userId(), DISTANCE)).isEqualTo(first.distance());
	}

	@Test
	@DisplayName("INSERT를 한 줄씩 보내지 않고 JDBC 배치로 묶어 보낸다")
	void insertsInJdbcBatches() throws Exception {
		givenRunningRecords(records(1.0));
		INSERT_CALLS.set(0);

		runJob();

		// 2406행을 500건씩 묶으면 5번 안팎이다. 한 줄씩이면 2406번이다
		assertThat(INSERT_CALLS.get()).isBetween(1, 20);
	}

	@Test
	@DisplayName("두 번째 통계를 저장하는 도중(여러 묶음 중간)에 실패하면, 첫 번째 통계의 교체까지 모두 롤백돼 이전 결과가 그대로 남는다")
	void keepsPreviousResultWhenFailingInTheMiddleOfSecondStatistic() throws Exception {
		List<GetRunningRecordAppResponseDto> before = records(1.0);
		givenRunningRecords(before);
		runJob();
		Map<UUID, Double> previousDistances = new java.util.HashMap<>();
		Map<UUID, Double> previousPaces = new java.util.HashMap<>();
		before.forEach(r -> {
			previousDistances.put(r.userId(), statistics(r.userId(), DISTANCE));
			previousPaces.put(r.userId(), statistics(r.userId(), PACE));
		});

		// 새 실행의 1903번째 INSERT에서 실패하도록 DB에 장치를 건다. 누적 거리 1203행을 모두 넣고(= 첫 번째 통계의 교체가 끝나고),
		// 평균 페이스의 첫 묶음 500행이 DB로 나간 뒤다. 시퀀스는 롤백되지 않으므로 이 실행 안에서의 INSERT 순번을 센다
		jdbcTemplate.execute("create sequence fail_seq");
		jdbcTemplate.execute("""
			create function fail_at_1903() returns trigger as $$
			begin
				if nextval('fail_seq') >= 1903 then raise exception 'INSERT 1903번째에서 일부러 실패'; end if;
				return new;
			end $$ language plpgsql""");
		jdbcTemplate.execute(
			"create trigger fail_trigger before insert on p_recap for each row execute function fail_at_1903()");
		givenRunningRecords(records(3.0));

		JobExecution execution = runJob();

		assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
		// 행 수도, 두 통계의 값도 이전 결과 그대로다 (삭제도 롤백됐고, 새로 넣던 행은 하나도 남지 않았다)
		assertThat(rowCount()).isEqualTo(USERS * 2);
		for (GetRunningRecordAppResponseDto r : before) {
			assertThat(statistics(r.userId(), DISTANCE)).isEqualTo(previousDistances.get(r.userId()));
			assertThat(statistics(r.userId(), PACE)).isEqualTo(previousPaces.get(r.userId()));
		}
	}

	/** 사용자마다 기록 1건. 거리·페이스를 겹치기도 하게(순위 동점) 만든다. scale로 이전 결과와 다른 값을 만든다 */
	private List<GetRunningRecordAppResponseDto> records(double scale) {
		// 같은 USER ID가 두 실행에서 같아야 "교체"를 확인할 수 있으므로 사용자 ID는 순번으로 고정한다
		return IntStream.range(0, USERS).mapToObj(i -> GetRunningRecordAppResponseDto.builder()
			.id(UUID.randomUUID())
			.userId(new UUID(0, i + 1))
			.distance((3 + (i % 37) * 0.5) * scale)
			.pace(4.0 + (i % 23) * 0.25)
			.duration(Duration.ofMinutes(30))
			.createdAt(LocalDateTime.parse("2025-03-01T07:00").plusSeconds(i))
			.build()).toList();
	}

	private void givenRunningRecords(List<GetRunningRecordAppResponseDto> records) {
		when(runningRecordClient.findRunningRecords(any(), any(), any(), any(), anyInt()))
			.thenAnswer(invocation -> {
				LocalDateTime lastCreatedAt = invocation.getArgument(2);
				// 이미 읽은 기록 다음부터 500건씩 준다
				List<GetRunningRecordAppResponseDto> remaining = records.stream()
					.filter(r -> lastCreatedAt == null || r.createdAt().isAfter(lastCreatedAt))
					.toList();
				List<GetRunningRecordAppResponseDto> page = new ArrayList<>(remaining.stream().limit(500).toList());
				return new RunningRecordPage(page, remaining.size() <= 500);
			});
	}

	private JobExecution runJob() throws Exception {
		return jobLauncherTestUtils.launchJob(new JobParametersBuilder()
			.addString("targetMonth", MONTH)
			.addLong("time", System.nanoTime())
			.toJobParameters());
	}

	private void assertRow(UUID userId, String name, double statistics, double average, double percentile) {
		Map<String, Object> row = jdbcTemplate.queryForMap(
			"select statistics, average_statistics, user_percentile from p_recap where user_id = ? and name = ?",
			userId, name);
		assertThat((Double)row.get("statistics")).isCloseTo(statistics, within(1e-9));
		assertThat((Double)row.get("average_statistics")).isCloseTo(average, within(1e-9));
		assertThat((Double)row.get("user_percentile")).isCloseTo(percentile, within(1e-9));
	}

	private Double statistics(UUID userId, String name) {
		return jdbcTemplate.queryForObject(
			"select statistics from p_recap where user_id = ? and name = ?", Double.class, userId, name);
	}

	private int rowCount() {
		return jdbcTemplate.queryForObject("select count(*) from p_recap", Integer.class);
	}

	/** DataSource를 감싸서, p_recap으로 나가는 INSERT 실행 횟수를 센다 */
	@TestConfiguration(proxyBeanMethods = false)
	static class StatementCounterConfig {

		@Bean
		static BeanPostProcessor insertCountingDataSource() {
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
					if (method.getName().equals("prepareStatement") && args[0] instanceof String sql
						&& sql.toLowerCase().startsWith("insert into p_recap")) {
						return wrapInsert((PreparedStatement)result);
					}
					return result;
				});
		}

		private static PreparedStatement wrapInsert(PreparedStatement statement) {
			return (PreparedStatement)java.lang.reflect.Proxy.newProxyInstance(
				StatementCounterConfig.class.getClassLoader(), new Class<?>[] {PreparedStatement.class},
				(proxy, method, args) -> {
					if (method.getName().equals("executeBatch") || method.getName().equals("executeUpdate")
						|| method.getName().equals("execute")) {
						INSERT_CALLS.incrementAndGet();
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

		/** 이미 감싼 DataSource를 다시 감싸지 않기 위한 표식 */
		interface CountingMarker {
		}
	}
}
