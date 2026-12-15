package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;
import com.zaxxer.hikari.HikariDataSource;

/**
 * S3 업로드가 진행 중일 때 워커가 DB 연결을 붙잡고 있지 않은지 확인한다.
 *
 * <p>업로드(네트워크 대기)가 DB 트랜잭션 안에 있으면 워커 수만큼 연결이 "idle in transaction"으로 묶여 워커 수가 커넥션 풀 크기에
 * 묶인다. 이 테스트는 느린 저장소로 업로드를 일부러 붙잡아 둔 채, 테스트와 별개의 연결로 PostgreSQL의 pg_stat_activity를 보고
 * 커넥션 풀(Hikari)의 사용 중 연결 수를 본다. 둘 다 0이어야 한다. 풀 수치를 같이 보는 이유: 트랜잭션 밖에서 JPA/JDBC에 접근해
 * 연결이 스레드에 묶이는 경우는 자동 커밋 상태라 pg_stat_activity에서는 "idle"로 보이지만 풀에서는 사용 중으로 잡히기 때문이다.</p>
 */
@SpringBootTest(properties = {
	"recap.file.grid-size=4",
	"recap.file.chunk-size=20"
})
@Import({PostgresContainerConfig.class, FlociS3Config.class})
@SpringBatchTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RecapFileConnectionTest {

	private static final String MONTH = "2026-11";
	private static final int GRID_SIZE = 4;

	@Autowired
	private JobLauncherTestUtils jobLauncherTestUtils;

	@Autowired
	void selectRecapFileJob(JobLauncherTestUtils utils, @Qualifier("recapFileJob") Job recapFileJob) {
		utils.setJob(recapFileJob);
	}

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private DataSource dataSource;

	@MockitoSpyBean
	private RecapFileStorage storage;

	@MockitoBean
	private RunningRecordClient runningRecordClient;

	private final ExecutorService launcher = Executors.newSingleThreadExecutor();

	/** 테스트가 실패하거나 끝나도 붙잡힌 업로드가 풀려나게 한다(안 풀면 워커 스레드가 남는다) */
	private final CountDownLatch release = new CountDownLatch(1);

	@BeforeEach
	void clean() {
		new RecapFileFixture(jdbcTemplate).clearAll();
		FlociS3Config.clearBucket();
		reset(storage);
	}

	@AfterEach
	void tearDown() {
		release.countDown();
		launcher.shutdownNow();
	}

	@Test
	@Timeout(120)
	@DisplayName("워커 전부가 S3 업로드 중일 때 DB 연결을 붙잡고 있지 않다 (idle in transaction 0개, 풀의 사용 중 연결 0개)")
	void workersHoldNoDatabaseConnectionWhileUploading() throws Exception {
		RecapFileFixture fixture = new RecapFileFixture(jdbcTemplate);
		fixture.calculated(MONTH, 200, "CALCULATED");

		// 워커마다 첫 업로드에서 멈춘다: 모든 워커가 업로드 안에 들어와 있는 순간을 만든다
		CountDownLatch insideUpload = new CountDownLatch(GRID_SIZE);
		doAnswer(invocation -> {
			insideUpload.countDown();
			if (!release.await(60, TimeUnit.SECONDS)) {
				throw new IllegalStateException("테스트가 업로드를 풀어 주지 않았다");
			}
			return invocation.callRealMethod();
		}).when(storage).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

		CompletableFuture<JobExecution> job = CompletableFuture.supplyAsync(this::launch, launcher);
		assertThat(insideUpload.await(60, TimeUnit.SECONDS)).as("워커 %d개가 모두 업로드에 들어왔다", GRID_SIZE).isTrue();

		// 풀 수치부터 읽는다(JDBC를 쓰지 않으므로 이 읽기가 연결을 쓰지 않는다)
		HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
		int activeConnections = hikari.getHikariPoolMXBean().getActiveConnections();
		List<Map<String, Object>> sessions = jdbcTemplate.queryForList("""
			select pid, state, left(query, 80) as query from pg_stat_activity
			where datname = current_database() and pid <> pg_backend_pid() and state <> 'idle'""");
		long idleInTransaction = sessions.stream().filter(s -> "idle in transaction".equals(s.get("state"))).count();

		release.countDown();
		JobExecution execution = job.get(60, TimeUnit.SECONDS);

		// 하나가 틀려도 다른 수치를 같이 보이도록 모아서 검사한다
		assertSoftly(softly -> {
			softly.assertThat(idleInTransaction).as("업로드 중 idle in transaction 세션: %s", sessions).isZero();
			softly.assertThat(activeConnections).as("업로드 중 풀의 사용 중 연결 수").isZero();
		});
		// 풀어 준 뒤에는 정상으로 끝난다
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(fixture.pendingCount(fixture.publicationId(MONTH))).isZero();
	}

	private JobExecution launch() {
		try {
			return jobLauncherTestUtils.launchJob(new JobParametersBuilder()
				.addString("targetMonth", MONTH)
				.addLong("time", System.nanoTime())
				.toJobParameters());
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
