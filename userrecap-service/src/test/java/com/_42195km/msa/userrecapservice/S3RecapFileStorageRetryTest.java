package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com._42195km.msa.userrecapservice.infrastructure.file.RecapFileProperties;
import com._42195km.msa.userrecapservice.infrastructure.file.S3ClientFactory;
import com._42195km.msa.userrecapservice.infrastructure.file.S3RecapFileStorage;
import com.sun.net.httpserver.HttpServer;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * 일시적 실패에서의 재시도를 가짜 S3 서버(JDK HttpServer)로 확인한다. 에뮬레이터는 실패를 흉내 낼 수 없어서 따로 둔다.
 * 실제 애플리케이션과 같은 S3ClientFactory로 클라이언트를 만들므로, 설정(최대 시도 횟수)이 실제로 먹는지를 본다.
 */
class S3RecapFileStorageRetryTest {

	private HttpServer server;
	private S3Client client;

	@AfterEach
	void stop() {
		if (client != null) {
			client.close();
		}
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	@DisplayName("503(요청 제한/일시 장애)이 세 번 나고 네 번째에 성공하면 올라간다 (SDK 기본 3회가 아니라 설정한 5회가 적용된다)")
	void retriesTransientServerErrors() throws IOException {
		List<String> requests = startServer(attempt -> attempt <= 3 ? 503 : 200);
		S3RecapFileStorage storage = storage(5);

		storage.put("recaps/2026-11/a.html", "<html>한글</html>");

		assertThat(requests).hasSize(4);
		assertThat(requests).allMatch(r -> r.startsWith("PUT /bucket-x/recaps/2026-11/a.html"));
	}

	@Test
	@DisplayName("계속 503이면 최대 시도 횟수만큼만 보내고 예외를 던진다 (무한히 재시도하지 않는다)")
	void givesUpAfterMaxAttempts() throws IOException {
		List<String> requests = startServer(attempt -> 503);
		S3RecapFileStorage storage = storage(3);

		assertThatThrownBy(() -> storage.put("recaps/2026-11/a.html", "x")).isInstanceOf(S3Exception.class);

		assertThat(requests).hasSize(3);
	}

	@Test
	@DisplayName("403처럼 다시 해도 소용없는 오류는 재시도하지 않는다")
	void doesNotRetryClientErrors() throws IOException {
		List<String> requests = startServer(attempt -> 403);
		S3RecapFileStorage storage = storage(5);

		assertThatThrownBy(() -> storage.put("recaps/2026-11/a.html", "x")).isInstanceOf(S3Exception.class);

		assertThat(requests).hasSize(1);
	}

	/** attempt(1부터)에 대한 상태 코드를 정하는 가짜 서버를 띄우고, 받은 요청 줄을 모은 목록을 돌려준다 */
	private List<String> startServer(IntUnaryOperator statusByAttempt) throws IOException {
		List<String> requests = new CopyOnWriteArrayList<>();
		AtomicInteger attempts = new AtomicInteger();
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			exchange.getRequestBody().readAllBytes(); // 본문을 다 읽어야 연결이 깨지지 않는다
			requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
			int status = statusByAttempt.applyAsInt(attempts.incrementAndGet());
			byte[] body = status == 200 ? new byte[0] : ("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>"
				+ (status == 503 ? "SlowDown" : "AccessDenied") + "</Code><Message>m</Message></Error>")
				.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/xml");
			exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
			if (body.length > 0) {
				exchange.getResponseBody().write(body);
			}
			exchange.close();
		});
		server.start();
		return requests;
	}

	private S3RecapFileStorage storage(int maxAttempts) {
		RecapFileProperties properties = new RecapFileProperties(
			new RecapFileProperties.S3("bucket-x", "ap-northeast-2", "http://127.0.0.1:" + server.getAddress().getPort(),
				true, "test", "test", maxAttempts), 4, 100, Duration.ofMinutes(5), Duration.ofDays(30));
		client = S3ClientFactory.create(properties.s3());
		return new S3RecapFileStorage(client, properties);
	}
}
