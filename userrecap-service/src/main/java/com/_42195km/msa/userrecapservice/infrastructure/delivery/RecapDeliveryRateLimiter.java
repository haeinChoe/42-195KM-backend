package com._42195km.msa.userrecapservice.infrastructure.delivery;

import java.util.concurrent.locks.LockSupport;

/**
 * 여러 발송 워커가 함께 쓰는 초당 발송 속도 제한기(Smooth slot pacing).
 *
 * <p>다음 발송 가능 시각(nanos)을 락 안에서 계산해 예약만 하고, 실제 대기는 락 밖에서
 * {@link LockSupport#parkNanos}로 수행해 다른 워커의 예약을 막지 않는다.</p>
 */
public class RecapDeliveryRateLimiter {

	private final long intervalNanos;
	private long nextAllowedNanos;

	public RecapDeliveryRateLimiter(double permitsPerSecond) {
		if (permitsPerSecond <= 0) {
			throw new IllegalArgumentException("permitsPerSecond는 0보다 커야 합니다: " + permitsPerSecond);
		}
		this.intervalNanos = Math.max(1L, Math.round(1_000_000_000.0 / permitsPerSecond));
		this.nextAllowedNanos = System.nanoTime();
	}

	public void acquire() {
		long waitNanos;
		synchronized (this) {
			long now = System.nanoTime();
			long scheduled = Math.max(now, nextAllowedNanos);
			nextAllowedNanos = scheduled + intervalNanos;
			waitNanos = scheduled - now;
		}
		if (waitNanos > 0) {
			LockSupport.parkNanos(waitNanos);
		}
	}
}
