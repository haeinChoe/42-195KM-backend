package com._42195km.msa.userrecapservice.infrastructure.delivery;

import java.net.URI;
import java.time.Duration;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.SesV2ClientBuilder;

/**
 * AWS SES v2 클라이언트 생성기.
 *
 * <p>재시도는 tasklet이 rate limiter와 백오프를 거쳐 직접 제어하고 attemptCount에 정확히 기록하므로,
 * SDK 내부 재시도는 maxAttempts(1)로 꺼서 재시도가 곱해지지 않게 한다.</p>
 */
public final class SesClientFactory {

	private SesClientFactory() {
	}

	public static SesV2Client create(RecapDeliveryProperties.Ses ses) {
		SesV2ClientBuilder builder = SesV2Client.builder()
			.region(Region.of(ses.region()))
			.credentialsProvider(credentials(ses))
			.overrideConfiguration(ClientOverrideConfiguration.builder()
				.retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder()
					.maxAttempts(1)
					.build())
				.apiCallAttemptTimeout(Duration.ofSeconds(15))
				.apiCallTimeout(Duration.ofSeconds(20))
				.build());
		if (ses.hasEndpoint()) {
			builder.endpointOverride(URI.create(ses.endpoint()));
		}
		return builder.build();
	}

	private static AwsCredentialsProvider credentials(RecapDeliveryProperties.Ses ses) {
		if (ses.hasStaticCredentials()) {
			return StaticCredentialsProvider.create(AwsBasicCredentials.create(ses.accessKey(), ses.secretKey()));
		}
		return DefaultCredentialsProvider.builder().build();
	}
}
