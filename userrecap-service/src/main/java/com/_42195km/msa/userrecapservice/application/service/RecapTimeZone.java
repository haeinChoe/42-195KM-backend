package com._42195km.msa.userrecapservice.application.service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 리캡이 "한 달"과 "자정"을 정하는 기준 시간대.
 *
 * <p>러닝 기록의 createdAt(LocalDateTime)은 서버 시계를 서울 시각으로 읽은 값이므로, 월의 경계도 서울 기준이어야 한다.
 * 서버 기본 시간대(JVM)에 기대지 않고 여기서 명시한다.</p>
 */
public final class RecapTimeZone {

	/** 어노테이션 속성(@Scheduled(zone))에도 쓰려고 문자열 상수로 따로 둔다 */
	public static final String SEOUL_ID = "Asia/Seoul";
	public static final ZoneId SEOUL = ZoneId.of(SEOUL_ID);

	private RecapTimeZone() {
	}

	/**
	 * 서버가 기록한 시각(LocalDateTime)을 오프셋이 있는 서울 시각으로 바꾼다. 없으면 null.
	 * LocalDateTime은 서버(JVM) 시계의 벽시계 값이므로 JVM 시간대로 시점을 정한 뒤 서울로 옮긴다.
	 * 모든 서비스를 Asia/Seoul로 띄우므로 두 시간대는 같지만, 실수로 다르게 띄워도 시점이 틀어지지 않게 한다.
	 */
	public static OffsetDateTime toSeoulOffset(LocalDateTime serverTime) {
		return serverTime == null
			? null
			: serverTime.atZone(ZoneId.systemDefault()).withZoneSameInstant(SEOUL).toOffsetDateTime();
	}
}
