package com._42195km.msa.userrecapservice.infrastructure.file;

import java.nio.charset.StandardCharsets;

import org.springframework.stereotype.Component;

import com._42195km.msa.userrecapservice.domain.repository.RecapFileStorage;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * RecapFileStorage의 S3 구현. 재시도는 S3Client에 설정돼 있다(S3ClientFactory) — 여기서 한 번 더 감싸면
 * 재시도가 곱해져서(예: 5 x 5회) 실패 확정이 한참 늦어진다.
 */
@Component
public class S3RecapFileStorage implements RecapFileStorage {

	/** 브라우저가 UTF-8로 읽도록 charset까지 명시한다. 없으면 한글이 깨질 수 있다 */
	static final String CONTENT_TYPE = "text/html; charset=UTF-8";

	private final S3Client s3Client;
	private final RecapFileProperties properties;

	public S3RecapFileStorage(S3Client recapS3Client, RecapFileProperties properties) {
		this.s3Client = recapS3Client;
		this.properties = properties;
	}

	@Override
	public void put(String key, String html) {
		s3Client.putObject(PutObjectRequest.builder()
				.bucket(properties.s3().bucket())
				.key(key)
				.contentType(CONTENT_TYPE)
				.build(),
			RequestBody.fromString(html, StandardCharsets.UTF_8));
	}
}
