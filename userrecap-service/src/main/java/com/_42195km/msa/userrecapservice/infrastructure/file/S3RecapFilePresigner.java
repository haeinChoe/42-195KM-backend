package com._42195km.msa.userrecapservice.infrastructure.file;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.domain.repository.RecapFilePresigner;

import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

/** AWS SDK v2 {@link S3Presigner}로 단기 presigned GET URL을 발급한다 */
@Component
public class S3RecapFilePresigner implements RecapFilePresigner {

	private final S3Presigner s3Presigner;
	private final RecapFileProperties properties;

	public S3RecapFilePresigner(S3Presigner recapS3Presigner, RecapFileProperties properties) {
		this.s3Presigner = recapS3Presigner;
		this.properties = properties;
	}

	@Override
	public URI presignGet(String key, Duration ttl) {
		if (!properties.s3().hasBucket()) {
			throw new IllegalStateException("recap.file.s3.bucket이 설정되지 않았습니다.");
		}
		GetObjectRequest getObject = GetObjectRequest.builder()
			.bucket(properties.s3().bucket())
			.key(key)
			.build();
		GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
			.signatureDuration(ttl)
			.getObjectRequest(getObject)
			.build();
		PresignedGetObjectRequest presigned = s3Presigner.presignGetObject(presignRequest);
		try {
			return presigned.url().toURI();
		} catch (URISyntaxException e) {
			throw new IllegalStateException("presigned URL을 URI로 바꿀 수 없습니다.", e);
		}
	}
}
