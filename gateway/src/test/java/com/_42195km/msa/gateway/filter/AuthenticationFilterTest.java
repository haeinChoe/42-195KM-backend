package com._42195km.msa.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

import reactor.core.publisher.Mono;

class AuthenticationFilterTest {

	private AtomicInteger authCalls;
	private GatewayFilterChain chain;
	private AuthenticationFilter filter;

	@BeforeEach
	void setUp() {
		authCalls = new AtomicInteger();
		WebClient.Builder webClientBuilder = WebClient.builder().exchangeFunction(request -> {
			authCalls.incrementAndGet();
			return Mono.error(new IllegalStateException("auth-service reject"));
		});
		chain = mock(GatewayFilterChain.class);
		when(chain.filter(any())).thenReturn(Mono.empty());
		filter = new AuthenticationFilter(webClientBuilder);
		ReflectionTestUtils.setField(filter, "authServiceUrl", "http://auth-service:19027");
	}

	@Test
	@DisplayName("GET /api/v1/userRecaps/links/{token} 은 Authorization 헤더 없이 통과한다")
	void allowsPublicRecapLinkGetWithoutToken() {
		MockServerWebExchange exchange = MockServerWebExchange.from(
			MockServerHttpRequest.get("/api/v1/userRecaps/links/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
				.build()
		);

		filter.filter(exchange, chain).block();

		verify(chain).filter(exchange);
		assertThat(authCalls.get()).isZero();
	}

	@Test
	@DisplayName("허용되지 않은 메서드나 하위 경로, 일반 리캡 조회 경로는 인증 검증을 탄다")
	void requiresAuthForOtherMethodsAndPaths() {
		String[] rejectedPaths = {
			"/api/v1/userRecaps/links/",
			"/api/v1/userRecaps/links/a/b",
			"/api/v1/userRecaps/links/..",
			"/api/v1/userRecaps/00000000-0000-0000-0000-000000000001"
		};

		MockServerWebExchange postExchange = MockServerWebExchange.from(
			MockServerHttpRequest.post("/api/v1/userRecaps/links/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA").build()
		);
		filter.filter(postExchange, chain).block();
		assertThat(postExchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

		for (String path : rejectedPaths) {
			MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
			filter.filter(exchange, chain).block();
			assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
		}

		assertThat(authCalls.get()).isEqualTo(1 + rejectedPaths.length);
		verify(chain, never()).filter(any());
	}

	@Test
	@DisplayName("내부 전용 경로(/internal/** 및 /*/internal/**)는 토큰 유무와 무관하게 403으로 차단한다")
	void blocksInternalPathsWithForbidden() {
		String[] internalPaths = {
			"/internal/users/emails",
			"/user-service/internal/users/emails",
			"/user-service/internal",
			"/userrecap-service/internal/test"
		};

		for (String path : internalPaths) {
			MockServerWebExchange withoutToken = MockServerWebExchange.from(MockServerHttpRequest.post(path).build());
			filter.filter(withoutToken, chain).block();
			assertThat(withoutToken.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

			MockServerWebExchange withToken = MockServerWebExchange.from(
				MockServerHttpRequest.post(path).header("Authorization", "Bearer dummy").build());
			filter.filter(withToken, chain).block();
			assertThat(withToken.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
		}

		assertThat(authCalls.get()).isZero();
		verify(chain, never()).filter(any());
	}
}
