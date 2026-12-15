package com._42195km.msa.userrecapservice.presentation.controller;

import java.net.URI;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com._42195km.msa.userrecapservice.application.service.RecapLinkService;

import lombok.RequiredArgsConstructor;

/**
 * 메일에 담긴 고정 열람 링크로 들어온 요청을 단기 S3 presigned URL(302)로 넘긴다.
 * 토큰 자체가 열람 인증 수단이라 게이트웨이에서도 인증 없이 통과시킨다.
 */
@RestController
@RequestMapping("/api/v1/userRecaps/links")
@RequiredArgsConstructor
public class RecapLinkController {

	private final RecapLinkService recapLinkService;

	@GetMapping("/{token}")
	public ResponseEntity<Void> openRecapLink(@PathVariable("token") String token) {
		URI presignedUrl = recapLinkService.resolvePresignedUrl(token);
		return ResponseEntity.status(HttpStatus.FOUND)
			.location(presignedUrl)
			.cacheControl(CacheControl.noStore())
			.header("Referrer-Policy", "no-referrer")
			.build();
	}
}
