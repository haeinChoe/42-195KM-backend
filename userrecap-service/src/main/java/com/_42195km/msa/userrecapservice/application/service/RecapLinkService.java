package com._42195km.msa.userrecapservice.application.service;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDateTime;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.domain.model.RecapDeliveryOutbox;
import com._42195km.msa.userrecapservice.domain.model.RecapLink;
import com._42195km.msa.userrecapservice.domain.model.RecapLinkToken;
import com._42195km.msa.userrecapservice.domain.repository.RecapFilePresigner;
import com._42195km.msa.userrecapservice.domain.repository.RecapLinkRepository;
import com._42195km.msa.userrecapservice.infrastructure.file.RecapFileProperties;

import lombok.RequiredArgsConstructor;

/**
 * 메일용 고정 리캡 열람 링크 토큰을 발급하고, 사용자가 링크를 열 때 단기 S3 presigned GET URL로 바꿔 준다.
 *
 * <p>배치에서 presigned URL을 직접 넣어 보내면 ECS 작업 역할 자격 증명 만료(기본 6시간)와 함께 링크도 죽어 버리므로,
 * 메일에는 30일짜리 고정 토큰 링크를 담고 열 때마다 5분짜리 presigned URL을 새로 서명한다.</p>
 */
@Service
@RequiredArgsConstructor
public class RecapLinkService {

	private final RecapLinkRepository linkRepository;
	private final RecapFilePresigner filePresigner;
	private final RecapFileProperties properties;
	private final Clock clock;

	/**
	 * 발송 대상에 대한 새 불투명 토큰을 발급해 해시만 DB에 저장하고, 메일에 넣을 원문 토큰을 돌려준다.
	 * 재발송 시 호출할 때마다 새 토큰 행이 추가되므로(outbox 1:N) 앞서 나간 메일의 링크도 유효기간 동안 유지된다.
	 */
	@Transactional
	public String issue(RecapDeliveryOutbox outbox, String targetMonth) {
		String rawToken = RecapLinkToken.generate();
		LocalDateTime now = LocalDateTime.now(clock);
		RecapLink link = RecapLink.issue(
			RecapLinkToken.sha256Hex(rawToken),
			outbox,
			targetMonth,
			outbox.getUserId(),
			now,
			now.plus(properties.linkTtl())
		);
		linkRepository.save(link);
		return rawToken;
	}

	/**
	 * 원문 토큰을 검증하고 단기 presigned GET URL을 만든다.
	 * 메일 스캐너 선조회와 사용자의 반복 열람을 허용하므로 다회 사용이 가능하며 DB 쓰기를 하지 않는다.
	 */
	@Transactional(readOnly = true)
	public URI resolvePresignedUrl(String rawToken) {
		if (!RecapLinkToken.isValidFormat(rawToken)) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_LINK_NOT_FOUND);
		}
		RecapLink link = linkRepository.findByTokenHash(RecapLinkToken.sha256Hex(rawToken))
			.orElseThrow(() -> CustomBusinessException.from(UserRecapServiceCode.RECAP_LINK_NOT_FOUND));
		if (link.isExpired(LocalDateTime.now(clock))) {
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_LINK_EXPIRED);
		}
		return filePresigner.presignGet(link.fileKey(), properties.presignedTtl());
	}
}
