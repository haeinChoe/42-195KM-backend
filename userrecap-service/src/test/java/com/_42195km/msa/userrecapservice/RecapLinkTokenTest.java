package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com._42195km.msa.userrecapservice.domain.model.RecapLinkToken;

class RecapLinkTokenTest {

	@Test
	@DisplayName("생성한 토큰은 43자 URL-safe Base64이며 중복 없이 생성된다")
	void generatesUniqueUrlSafeTokens() {
		Set<String> generated = new HashSet<>();
		for (int i = 0; i < 100; i++) {
			String token = RecapLinkToken.generate();
			assertThat(token).hasSize(43);
			assertThat(RecapLinkToken.isValidFormat(token)).isTrue();
			generated.add(token);
		}
		assertThat(generated).hasSize(100);
	}

	@Test
	@DisplayName("SHA-256 해시는 항상 64자 소문자 hex이고 같은 입력에 같은 값을 낸다")
	void hashesTokenDeterministically() {
		String token = RecapLinkToken.generate();
		String first = RecapLinkToken.sha256Hex(token);
		String second = RecapLinkToken.sha256Hex(token);

		assertThat(first).hasSize(64).matches("[0-9a-f]{64}");
		assertThat(first).isEqualTo(second);
		assertThat(first).isNotEqualTo(token);
	}

	@Test
	@DisplayName("길이가 다르거나 URL-safe Base64 밖의 문자가 있으면 형식 검증을 통과하지 못한다")
	void rejectsInvalidFormats() {
		String valid = RecapLinkToken.generate();
		assertThat(RecapLinkToken.isValidFormat(null)).isFalse();
		assertThat(RecapLinkToken.isValidFormat("")).isFalse();
		assertThat(RecapLinkToken.isValidFormat(valid.substring(0, 42))).isFalse();
		assertThat(RecapLinkToken.isValidFormat(valid + "A")).isFalse();
		assertThat(RecapLinkToken.isValidFormat("+" + valid.substring(1))).isFalse();
		assertThat(RecapLinkToken.isValidFormat("/" + valid.substring(1))).isFalse();
		assertThat(RecapLinkToken.isValidFormat(valid.substring(0, 42) + "=")).isFalse();
		assertThat(RecapLinkToken.isValidFormat(" " + valid.substring(1))).isFalse();
	}
}
