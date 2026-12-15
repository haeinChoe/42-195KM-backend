package com._42195km.msa.userrecapservice.application.dto;

import java.util.List;

/**
 * 리캡 HTML 파일에 그대로 찍을 값. 단위와 문구는 만들 때 이미 정해져 있어서 템플릿은 글자를 붙여 출력하기만 한다.
 * 사용자를 알아볼 수 있는 값(id, 이메일)은 일부러 담지 않는다. 파일은 링크를 받은 사람만 열 수 있어야 하고,
 * 그 링크가 다른 곳에 남더라도 파일 안에서 사용자가 드러나지 않게 하려는 것이다.
 *
 * @param title 예: "2026년 11월 러닝 리캡"
 * @param items 통계 항목별 내용 (표시 순서대로)
 */
public record RecapFileView(String title, List<Item> items) {

	/**
	 * @param name 항목 이름 (예: "누적 거리")
	 * @param value 이 사용자의 값, 단위 포함 (예: "42.5 km")
	 * @param average 전체 사용자 평균, 단위 포함
	 * @param comparison 평균과 비교한 한 줄 (예: "평균보다 11.3 km 더 달렸어요")
	 * @param percentile 순위 문구 (예: "상위 12.3%")
	 * @param percentileBar 막대 그래프를 채울 비율(0~100). 순위가 높을수록 크다
	 */
	public record Item(String name, String value, String average, String comparison, String percentile,
					   int percentileBar) {
	}
}
