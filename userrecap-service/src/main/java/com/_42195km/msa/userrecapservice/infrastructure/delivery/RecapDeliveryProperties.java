package com._42195km.msa.userrecapservice.infrastructure.delivery;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 리캡 메일 발송 배치(recapDeliveryJob)의 설정. 접두사는 {@code recap.delivery}.
 *
 * <p>canonical constructor 1개만 둔다 (Spring Boot {@code @ConfigurationProperties} 생성자 바인딩 규칙).</p>
 */
@ConfigurationProperties(prefix = "recap.delivery")
public record RecapDeliveryProperties(
	@DefaultValue Ses ses,
	@DefaultValue("4") int gridSize,
	@DefaultValue("100") int chunkSize,
	@DefaultValue("14.0") double rateLimitPerSecond,
	@DefaultValue("3") int maxSendAttempts,
	@DefaultValue("200ms") Duration retryBackoff,
	@DefaultValue("") String publicBaseUrl
) {

	public RecapDeliveryProperties {
		if (gridSize < 1) {
			throw new IllegalArgumentException("recap.delivery.grid-size는 1 이상이어야 합니다: " + gridSize);
		}
		if (chunkSize < 1) {
			throw new IllegalArgumentException("recap.delivery.chunk-size는 1 이상이어야 합니다: " + chunkSize);
		}
		if (rateLimitPerSecond <= 0) {
			throw new IllegalArgumentException("recap.delivery.rate-limit-per-second는 0보다 커야 합니다: " + rateLimitPerSecond);
		}
		if (maxSendAttempts < 1) {
			throw new IllegalArgumentException("recap.delivery.max-send-attempts는 1 이상이어야 합니다: " + maxSendAttempts);
		}
		if (retryBackoff == null || retryBackoff.isNegative()) {
			throw new IllegalArgumentException("recap.delivery.retry-backoff는 0 이상이어야 합니다: " + retryBackoff);
		}
	}

	public boolean hasPublicBaseUrl() {
		return publicBaseUrl != null && !publicBaseUrl.isBlank();
	}

	public record Ses(
		@DefaultValue("") String fromAddress,
		@DefaultValue("ap-northeast-2") String region,
		@DefaultValue("") String endpoint,
		@DefaultValue("") String accessKey,
		@DefaultValue("") String secretKey
	) {

		public boolean hasFromAddress() {
			return fromAddress != null && !fromAddress.isBlank();
		}

		public boolean hasEndpoint() {
			return endpoint != null && !endpoint.isBlank();
		}

		public boolean hasStaticCredentials() {
			return accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank();
		}
	}
}
