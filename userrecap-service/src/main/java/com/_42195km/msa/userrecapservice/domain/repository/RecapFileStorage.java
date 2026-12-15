package com._42195km.msa.userrecapservice.domain.repository;

/** 리캡 HTML 파일을 보관하는 저장소(S3)에 대한 포트 */
public interface RecapFileStorage {

	/**
	 * 키에 HTML을 올린다. 같은 키가 있으면 덮어쓴다(그래서 올린 뒤 표시 전에 죽어 다시 올려도 안전하다).
	 * 일시적인 실패(네트워크, 5xx, 요청 제한)는 구현이 정해진 횟수만큼 다시 시도하고, 그래도 실패하면 예외를 던진다.
	 */
	void put(String key, String html);
}
