package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com._42195km.msa.userrecapservice.infrastructure.delivery.RecapDeliveryRateLimiter;

class RecapDeliveryRateLimiterTest {

	@Test
	@DisplayName("여러 스레드에서 동시에 호출해도 초당 허용 속도(20건/초)를 넘기지 않는다")
	void enforcesSharedRateLimitAcrossThreads() throws Exception {
		RecapDeliveryRateLimiter limiter = new RecapDeliveryRateLimiter(20.0); // 50ms 간격
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			// 첫 슬롯 소비 후 5번 추가 획득 -> 최소 ~250ms 소요
			limiter.acquire();
			long startNanos = System.nanoTime();
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int i = 0; i < 5; i++) {
				tasks.add(() -> {
					limiter.acquire();
					return null;
				});
			}
			List<Future<Void>> futures = pool.invokeAll(tasks);
			for (Future<Void> future : futures) {
				future.get();
			}
			long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
			assertThat(elapsedMs).isGreaterThanOrEqualTo(200L);
		} finally {
			pool.shutdownNow();
		}
	}
}
