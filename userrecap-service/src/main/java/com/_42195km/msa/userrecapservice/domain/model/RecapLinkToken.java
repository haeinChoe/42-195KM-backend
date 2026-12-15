package com._42195km.msa.userrecapservice.domain.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 메일 열람 링크에 쓰는 256비트 불투명 토큰 생성·검증·해시 유틸.
 *
 * <p>원문 토큰은 발송 시 메일에만 담고, DB에는 SHA-256 해시(소문자 hex 64자)만 저장한다.
 * URL-safe Base64(padding 제거)를 쓰면 32바이트가 정확히 43자가 된다.</p>
 */
public final class RecapLinkToken {

	private static final int BYTE_LENGTH = 32;
	static final int TOKEN_LENGTH = 43;
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
	private static final HexFormat HEX = HexFormat.of();

	private RecapLinkToken() {
	}

	/** 256비트 무작위 토큰(43자 URL-safe Base64)을 만든다 */
	public static String generate() {
		byte[] bytes = new byte[BYTE_LENGTH];
		RANDOM.nextBytes(bytes);
		return ENCODER.encodeToString(bytes);
	}

	/** DB 조회·저장에 쓰는 SHA-256 해시(소문자 hex 64자) */
	public static String sha256Hex(String rawToken) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HEX.formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 알고리즘을 찾을 수 없습니다.", e);
		}
	}

	/** 43자 URL-safe Base64([A-Za-z0-9_-]) 형식인지 확인한다. 형식 불량은 DB 조회 전에 거른다 */
	public static boolean isValidFormat(String rawToken) {
		if (rawToken == null || rawToken.length() != TOKEN_LENGTH) {
			return false;
		}
		for (int i = 0; i < rawToken.length(); i++) {
			char c = rawToken.charAt(i);
			boolean allowed = (c >= 'A' && c <= 'Z')
				|| (c >= 'a' && c <= 'z')
				|| (c >= '0' && c <= '9')
				|| c == '-'
				|| c == '_';
			if (!allowed) {
				return false;
			}
		}
		return true;
	}
}
