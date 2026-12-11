package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com._42195km.msa.userrecapservice.application.dto.client.RunningRecordPage;
import com._42195km.msa.userrecapservice.application.service.client.RunningRecordClient;
import com.sun.net.httpserver.HttpServer;

/** 러닝 기록 서비스 대신 작은 HTTP 서버를 띄워, 보내는 요청과 응답 해석이 API 규격에 맞는지 확인한다. */
@SpringBootTest
@Import(PostgresContainerConfig.class)
class RunningRecordClientTest {

	private static final String RESPONSE = """
		{"code":"RUNNING_RECORD_GET_ALL_SUCCESS","message":"ok","status":200,
		 "data":{"content":[{"id":"11111111-1111-1111-1111-111111111111",
		   "userId":"22222222-2222-2222-2222-222222222222",
		   "distance":5.5,"pace":6.0,"timer":"PT33M","createdAt":"2025-03-31T18:00:00"}],
		  "last":true,"totalElements":1}}
		""";

	private static HttpServer server;
	private static volatile String requestedPath;
	private static volatile String requestedQuery;
	private static volatile String requestedRole;

	@Autowired
	private RunningRecordClient runningRecordClient;

	@DynamicPropertySource
	static void runningRecordService(DynamicPropertyRegistry registry) throws IOException {
		server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		server.createContext("/", exchange -> {
			requestedPath = exchange.getRequestURI().getPath();
			requestedQuery = exchange.getRequestURI().getQuery();
			requestedRole = exchange.getRequestHeaders().getFirst("X-User-Role");
			byte[] body = RESPONSE.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		// Eureka 대신 이 주소를 runningrecord-service로 등록
		registry.add("spring.cloud.discovery.client.simple.instances.runningrecord-service[0].uri",
			() -> "http://localhost:" + server.getAddress().getPort());
	}

	@AfterAll
	static void stopServer() {
		server.stop(0);
	}

	@Test
	void requestsPeriodAndCursorAndReadsResponse() {
		// DB의 시각은 마이크로초까지 있다. 커서에서 잘리면 같은 기록을 다시 읽게 된다
		RunningRecordPage page = runningRecordClient.findRunningRecords(
			LocalDateTime.of(2025, 3, 1, 0, 0), LocalDateTime.of(2025, 4, 1, 0, 0),
			LocalDateTime.of(2025, 3, 2, 7, 0, 0, 123_456_000),
			UUID.fromString("33333333-3333-3333-3333-333333333333"), 500);

		assertThat(requestedPath).isEqualTo("/api/v1/app/running-records");
		assertThat(requestedQuery).contains(
			"startDate=2025-03-01T00:00:00", "endDate=2025-04-01T00:00:00",
			"lastCreatedAt=2025-03-02T07:00:00.123456", "lastId=33333333-3333-3333-3333-333333333333",
			"size=500");
		assertThat(requestedRole).isEqualTo("MASTER");

		assertThat(page.last()).isTrue();
		assertThat(page.content()).singleElement().satisfies(record -> {
			assertThat(record.distance()).isEqualTo(5.5);
			assertThat(record.duration()).isEqualTo(Duration.ofMinutes(33));
			assertThat(record.createdAt()).isEqualTo(LocalDateTime.of(2025, 3, 31, 18, 0));
		});
	}
}
