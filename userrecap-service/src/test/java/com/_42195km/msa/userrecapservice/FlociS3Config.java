package com._42195km.msa.userrecapservice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.floci.testcontainers.FlociContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.AlreadyExistsException;
import software.amazon.awssdk.services.sesv2.model.CreateEmailIdentityRequest;

/**
 * 테스트용 S3 에뮬레이터(Floci)와 그 접속 설정. 컨테이너는 테스트 JVM에서 하나만 띄우고 모든 컨텍스트가 같이 쓴다
 * (컨텍스트마다 띄우면 느리다. 종료는 Testcontainers의 Ryuk가 맡는다).
 * 이미지 태그는 고정한다(latest, nightly 금지). 2.6.0은 이 저장소의 infra/README.md(floci 시험)가 쓰는 버전과 같다.
 */
@TestConfiguration(proxyBeanMethods = false)
class FlociS3Config {

	static final String BUCKET = "recap-test-bucket";
	static final String FROM_ADDRESS = "noreply@42195km.example.com";
	static final String PUBLIC_BASE_URL = "https://recap.42195km.example.com";

	private static final FlociContainer FLOCI = new FlociContainer("floci/floci:2.6.0");
	private static final HttpClient HTTP = HttpClient.newHttpClient();
	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** 에뮬레이터에 직접 붙는 검증용 클라이언트. 애플리케이션의 클라이언트와 별개라서 올라간 것을 독립적으로 읽는다 */
	static final S3Client S3;

	static {
		FLOCI.start();
		S3 = S3Client.builder()
			.endpointOverride(URI.create(FLOCI.getEndpoint().toString()))
			.region(Region.of(FLOCI.getRegion()))
			.credentialsProvider(StaticCredentialsProvider.create(
				AwsBasicCredentials.create(FLOCI.getAccessKey(), FLOCI.getSecretKey())))
			.forcePathStyle(true)
			.build();
		ensureBucket();
		ensureSesIdentity();
	}

	@Bean
	DynamicPropertyRegistrar flociProperties() {
		return registry -> {
			registry.add("recap.file.s3.bucket", () -> BUCKET);
			registry.add("recap.file.s3.region", FLOCI::getRegion);
			registry.add("recap.file.s3.endpoint", () -> FLOCI.getEndpoint().toString());
			registry.add("recap.file.s3.path-style-access", () -> "true");
			registry.add("recap.file.s3.access-key", FLOCI::getAccessKey);
			registry.add("recap.file.s3.secret-key", FLOCI::getSecretKey);
			registry.add("recap.delivery.ses.endpoint", () -> FLOCI.getEndpoint().toString());
			registry.add("recap.delivery.ses.region", FLOCI::getRegion);
			registry.add("recap.delivery.ses.access-key", FLOCI::getAccessKey);
			registry.add("recap.delivery.ses.secret-key", FLOCI::getSecretKey);
			registry.add("recap.delivery.ses.from-address", () -> FROM_ADDRESS);
			registry.add("recap.delivery.public-base-url", () -> PUBLIC_BASE_URL);
			registry.add("recap.delivery.rate-limit-per-second", () -> "10000.0");
			registry.add("recap.delivery.retry-backoff", () -> "10ms");
		};
	}

	private static void ensureBucket() {
		try {
			S3.headBucket(HeadBucketRequest.builder().bucket(BUCKET).build());
		} catch (NoSuchBucketException e) {
			S3.createBucket(CreateBucketRequest.builder().bucket(BUCKET).build());
		}
	}

	private static void ensureSesIdentity() {
		try (SesV2Client ses = SesV2Client.builder()
			.endpointOverride(URI.create(FLOCI.getEndpoint().toString()))
			.region(Region.of(FLOCI.getRegion()))
			.credentialsProvider(StaticCredentialsProvider.create(
				AwsBasicCredentials.create(FLOCI.getAccessKey(), FLOCI.getSecretKey())))
			.build()) {
			ses.createEmailIdentity(CreateEmailIdentityRequest.builder().emailIdentity(FROM_ADDRESS).build());
		} catch (AlreadyExistsException ignored) {
		}
	}

	/** 버킷의 모든 객체 키. 1000개를 넘어도 모두 돌려준다 */
	static List<String> listKeys(String prefix) {
		List<String> keys = new ArrayList<>();
		S3.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(BUCKET).prefix(prefix).build())
			.contents().forEach(o -> keys.add(o.key()));
		return keys;
	}

	/** 테스트 사이에 객체를 비운다 */
	static void clearBucket() {
		List<ObjectIdentifier> ids = new ArrayList<>();
		S3.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(BUCKET).build()).contents()
			.stream().map(S3Object::key).forEach(k -> ids.add(ObjectIdentifier.builder().key(k).build()));
		for (int i = 0; i < ids.size(); i += 1000) {
			S3.deleteObjects(DeleteObjectsRequest.builder().bucket(BUCKET)
				.delete(Delete.builder().objects(ids.subList(i, Math.min(i + 1000, ids.size()))).build()).build());
		}
	}

	/** Floci SES가 저장한 발송 메일 목록을 GET /_aws/ses 로 조회한다 */
	static List<Map<String, Object>> sentEmails() {
		try {
			HttpRequest request = HttpRequest.newBuilder(URI.create(FLOCI.getEndpoint().toString() + "/_aws/ses"))
				.GET()
				.build();
			HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (response.statusCode() != 200) {
				throw new IllegalStateException("Floci /_aws/ses 조회 실패: status=" + response.statusCode() + " body=" + response.body());
			}
			JsonNode root = MAPPER.readTree(response.body());
			JsonNode array = root.isArray() ? root
				: root.has("messages") ? root.get("messages")
				: root.has("Messages") ? root.get("Messages")
				: firstArrayField(root);
			if (array == null || !array.isArray()) {
				return List.of();
			}
			return MAPPER.convertValue(array, new TypeReference<>() {});
		} catch (Exception e) {
			throw new IllegalStateException("Floci /_aws/ses 파싱 실패", e);
		}
	}

	private static JsonNode firstArrayField(JsonNode root) {
		var fields = root.fields();
		while (fields.hasNext()) {
			var entry = fields.next();
			if (entry.getValue().isArray()) {
				return entry.getValue();
			}
		}
		return null;
	}
}
