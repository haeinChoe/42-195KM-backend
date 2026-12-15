package com._42195km.msa.userrecapservice.infrastructure.file;

import java.net.URI;
import java.time.Duration;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** 설정으로 S3Client를 만든다. 빈 설정(RecapFileConfig)과 테스트가 같은 방식으로 클라이언트를 만들도록 따로 뒀다 */
public final class S3ClientFactory {

	private S3ClientFactory() {
	}

	public static S3Client create(RecapFileProperties.S3 s3) {
		S3ClientBuilder builder = S3Client.builder()
			.region(Region.of(s3.region()))
			.credentialsProvider(credentials(s3))
			.overrideConfiguration(ClientOverrideConfiguration.builder()
				// 일시적 실패(IO 오류, 5xx, 요청 제한(503 SlowDown, 429))만 지수 백오프로 다시 시도한다. 403이나 404처럼
				// 다시 해도 소용없는 오류는 다시 시도하지 않는다 (SDK v2 표준 재시도 전략)
				.retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder()
					.maxAttempts(s3.maxAttempts())
					.build())
				// 응답이 오지 않는 연결에서 파티션이 영원히 멈추지 않게 한다. 한 번의 시도와 재시도를 포함한 전체에 상한을 둔다
				.apiCallAttemptTimeout(Duration.ofSeconds(30))
				.apiCallTimeout(Duration.ofMinutes(2))
				.build());
		if (s3.hasEndpoint()) {
			builder.endpointOverride(URI.create(s3.endpoint()))
				.forcePathStyle(s3.pathStyleAccess());
		} else if (s3.pathStyleAccess()) {
			builder.forcePathStyle(true);
		}
		return builder.build();
	}

	/** presigned URL 서명용 클라이언트. S3Client와 같은 리전·자격 증명·엔드포인트·path-style 규칙을 쓴다 */
	public static S3Presigner createPresigner(RecapFileProperties.S3 s3) {
		S3Presigner.Builder builder = S3Presigner.builder()
			.region(Region.of(s3.region()))
			.credentialsProvider(credentials(s3));
		if (s3.hasEndpoint()) {
			builder.endpointOverride(URI.create(s3.endpoint()));
		}
		if (s3.pathStyleAccess()) {
			builder.serviceConfiguration(S3Configuration.builder()
				.pathStyleAccessEnabled(true)
				.build());
		}
		return builder.build();
	}

	/**
	 * 정적 키가 설정돼 있으면(로컬/테스트) 그것을, 아니면 기본 체인을 쓴다(AWS의 ECS 태스크 역할, 환경 변수, 프로파일 순).
	 * 정적 키를 AWS 환경에 두지 않는 것이 원칙이므로 운영 설정에는 키 값을 넣지 않는다.
	 */
	private static AwsCredentialsProvider credentials(RecapFileProperties.S3 s3) {
		if (s3.hasStaticCredentials()) {
			return StaticCredentialsProvider.create(AwsBasicCredentials.create(s3.accessKey(), s3.secretKey()));
		}
		return DefaultCredentialsProvider.builder().build();
	}
}
