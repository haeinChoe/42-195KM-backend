package com._42195km.msa.userrecapservice.domain.model;

import java.util.UUID;

/**
 * 사용자 한 명의 월간 리캡 파일이 저장되는 위치(S3 객체 키): {@code recaps/{yyyy-MM}/{userId}.html}.
 * 파일을 만드는 배치와, 뒤 단계에서 내려받을 주소를 만드는 쪽이 같은 규칙을 쓰도록 한 곳에 둔다.
 */
public final class RecapFileKey {

	private RecapFileKey() {
	}

	public static String of(String targetMonth, UUID userId) {
		return "recaps/" + targetMonth + "/" + userId + ".html";
	}
}
