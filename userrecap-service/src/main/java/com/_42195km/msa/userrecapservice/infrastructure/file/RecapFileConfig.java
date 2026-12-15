package com._42195km.msa.userrecapservice.infrastructure.file;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com._42195km.msa.userrecapservice.application.service.RecapTimeZone;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * 리캡 파일 업로드에 쓰는 S3 클라이언트.
 *
 * <p>클라이언트를 만드는 일은 네트워크에 나가지 않는다. 자격 증명도 첫 요청 때 찾는다. 그래서 S3가 없는 환경(S3를 쓰지 않는
 * 기존 테스트, 로컬 개발)에서도 서버가 뜬다. 파일 작업만 시작 단계에서 설정을 확인하고 실패한다(RecapFileJobConfig).</p>
 */
@Configuration
@EnableConfigurationProperties(RecapFileProperties.class)
public class RecapFileConfig {

	/** 빈 이름을 s3Client가 아닌 것으로 한 이유: 같은 이름을 쓰는 다른 자동 설정과 겹치지 않게 하려는 것이다 */
	@Bean(destroyMethod = "close")
	public S3Client recapS3Client(RecapFileProperties properties) {
		return S3ClientFactory.create(properties.s3());
	}

	@Bean(destroyMethod = "close")
	public S3Presigner recapS3Presigner(RecapFileProperties properties) {
		return S3ClientFactory.createPresigner(properties.s3());
	}

	@Bean
	public Clock recapClock() {
		return Clock.system(RecapTimeZone.SEOUL);
	}
}
