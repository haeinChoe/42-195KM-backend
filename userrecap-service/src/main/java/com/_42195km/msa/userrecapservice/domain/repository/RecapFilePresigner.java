package com._42195km.msa.userrecapservice.domain.repository;

import java.net.URI;
import java.time.Duration;

/** 저장소(S3)의 리캡 파일에 대한 임시 읽기 URL(presigned GET URL)을 발급하는 포트 */
public interface RecapFilePresigner {

	/** 주어진 객체 키를 {@code ttl} 동안 내려받을 수 있는 presigned GET URL을 만든다 */
	URI presignGet(String key, Duration ttl);
}
