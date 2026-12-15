package com._42195km.msa.userrecapservice.infrastructure.file;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 리캡 파일 작업(recapFileJob)과 열람 링크 발급의 설정. 접두사는 {@code recap.file}.
 *
 * <p>기본값을 코드에 둔 이유: 테스트는 src/test/resources/application.yml이 운영 application.yml을 대신 읽혀서
 * (같은 이름의 파일은 클래스패스에서 먼저 나온 하나만 읽힌다) 운영 파일의 기본값이 보이지 않는다.
 * 그래서 S3를 쓰지 않는 기존 테스트도 설정 없이 뜰 수 있도록 값이 없어도 컨텍스트가 만들어지게 한다.</p>
 *
 * @param s3 S3 접속 설정
 * @param gridSize 파티션 수(= 동시에 파일을 올리는 워커 수). 워커는 S3 업로드 중 DB 연결을 잡지 않고 읽기와 표시 때만 짧게 쓴다.
 *                 그래서 풀 크기에 직접 묶이지 않지만, 풀보다 크게 두면 읽기와 표시가 연결을 서로 기다릴 수 있다.
 *                 기본값 8은 0.5 vCPU·1GB 환경(S3 지연 0/20/50ms) 측정에서 5만 명 10분 이내(83.3건/초) 목표를 넘는 최소 2의 거듭제곱이다
 *                 (50ms 지연 시 grid 4는 76.7건/초로 미달, grid 8은 153.3건/초)
 * @param chunkSize 한 묶음(워커의 tasklet 한 번)으로 읽고(리캡 조회 쿼리 1번), 올리고, 표시(UPDATE 1번)하는 사용자 수
 * @param presignedTtl 열람 링크 클릭 시 발급하는 S3 presigned GET URL 유효기간(기본 5분)
 * @param linkTtl 메일에 담는 고정 열람 토큰의 유효기간(기본 30일)
 */
@ConfigurationProperties(prefix = "recap.file")
public record RecapFileProperties(
	@DefaultValue S3 s3,
	@DefaultValue("8") int gridSize,
	@DefaultValue("100") int chunkSize,
	@DefaultValue("5m") Duration presignedTtl,
	@DefaultValue("30d") Duration linkTtl
) {

	public RecapFileProperties {
		if (gridSize < 1) {
			throw new IllegalArgumentException("recap.file.grid-size는 1 이상이어야 합니다: " + gridSize);
		}
		if (chunkSize < 1) {
			throw new IllegalArgumentException("recap.file.chunk-size는 1 이상이어야 합니다: " + chunkSize);
		}
		if (presignedTtl == null || presignedTtl.isZero() || presignedTtl.isNegative()) {
			throw new IllegalArgumentException("recap.file.presigned-ttl은 0보다 커야 합니다: " + presignedTtl);
		}
		if (linkTtl == null || linkTtl.isZero() || linkTtl.isNegative()) {
			throw new IllegalArgumentException("recap.file.link-ttl은 0보다 커야 합니다: " + linkTtl);
		}
	}

	/**
	 * @param bucket 파일을 올릴 버킷. 비어 있으면 파일 작업이 시작 단계에서 실패한다(기동은 막지 않는다. 새 환경 변수가 아직 없는
	 *               환경에서 리캡 계산과 조회까지 같이 죽지 않게 하려는 것이다)
	 * @param region 리전
	 * @param endpoint 에뮬레이터(Floci) 같은 대체 주소. 비워 두면 AWS의 실제 주소를 쓴다
	 * @param pathStyleAccess 주소를 {@code http://host/bucket/key} 형태로 만든다. 에뮬레이터는 버킷 이름의 서브도메인이 풀리지 않아 필요하다
	 * @param accessKey 정적 자격 증명. 로컬/테스트에서만 쓴다. 비워 두면 AWS의 기본 자격 증명 체인(ECS 태스크 역할 등)을 쓴다
	 * @param secretKey accessKey와 함께 쓴다
	 * @param maxAttempts 한 번의 업로드를 일시적 실패(네트워크 오류, 5xx, 요청 제한)에서 시도하는 최대 횟수(첫 시도 포함)
	 */
	public record S3(
		@DefaultValue("") String bucket,
		@DefaultValue("ap-northeast-2") String region,
		@DefaultValue("") String endpoint,
		@DefaultValue("false") boolean pathStyleAccess,
		@DefaultValue("") String accessKey,
		@DefaultValue("") String secretKey,
		@DefaultValue("5") int maxAttempts
	) {

		public boolean hasBucket() {
			return bucket != null && !bucket.isBlank();
		}

		public boolean hasEndpoint() {
			return endpoint != null && !endpoint.isBlank();
		}

		public boolean hasStaticCredentials() {
			return accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank();
		}
	}
}
