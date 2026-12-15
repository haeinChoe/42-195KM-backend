package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com._42195km.msa.userrecapservice.application.dto.RecapFileView;
import com._42195km.msa.userrecapservice.infrastructure.file.ThymeleafRecapHtmlRenderer;

/** 템플릿이 자기 완결적 HTML을 만들고 모든 값을 이스케이프하는지 확인한다. Spring 없이 돈다 */
class ThymeleafRecapHtmlRendererTest {

	private final ThymeleafRecapHtmlRenderer renderer = new ThymeleafRecapHtmlRenderer();

	@Test
	@DisplayName("값에 HTML이 들어 있어도 그대로 실행되지 않고 이스케이프되어 나온다 (모든 동적 값)")
	void escapesEveryDynamicValue() {
		String evil = "<script>alert(1)</script>";
		RecapFileView view = new RecapFileView("<b>제목</b>&", List.of(new RecapFileView.Item(
			evil + "name", "\"><img src=x onerror=alert(2)>value", "<i>avg</i>", "' onmouseover='alert(3)", "<u>pct</u>", 40)));

		String html = renderer.render(view);

		assertThat(html).doesNotContain("<script>alert", "<img src=x", "<b>제목</b>", "<i>avg</i>", "<u>pct</u>");
		assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;name")
			.contains("&lt;b&gt;제목&lt;/b&gt;&amp;")
			.contains("&quot;&gt;&lt;img src=x onerror=alert(2)&gt;value")
			.contains("&lt;i&gt;avg&lt;/i&gt;")
			.contains("&lt;u&gt;pct&lt;/u&gt;");
		// 속성 값에 끼어들 수 있는 자리(막대 너비)에는 정수만 들어간다
		assertThat(html).contains("width:40%");
	}

	@Test
	@DisplayName("자기 완결적이다: UTF-8 선언, 모바일 viewport, 인라인 CSS만, 스크립트와 외부 리소스 없음")
	void selfContainedDocument() {
		String html = renderer.render(new RecapFileView("2026년 11월 러닝 리캡", List.of(
			new RecapFileView.Item("누적 거리", "42.5 km", "31.2 km", "평균보다 11.3 km 더 달렸어요", "상위 12.3%", 88),
			new RecapFileView.Item("평균 페이스", "5분 30초/km", "5분 45초/km", "평균과 같아요", "상위 50.0%", 50))));

		assertThat(html).startsWith("<!DOCTYPE html>")
			.contains("<meta charset=\"UTF-8\">", "name=\"viewport\"", "<style>", "<title>2026년 11월 러닝 리캡</title>")
			.contains("lang=\"ko\"")
			.contains("누적 거리", "42.5 km", "31.2 km", "평균보다 11.3 km 더 달렸어요", "상위 12.3%",
				"평균 페이스", "5분 30초/km", "5분 45초/km", "상위 50.0%");
		// 외부 파일을 가리키는 것이 없다(http 주소, 스타일시트 링크, 스크립트, 이미지, 글꼴 가져오기)
		assertThat(html).doesNotContain("http", "<script", "<link", "<img", "@import", "url(", "th:text", "th:style", "xmlns");
		assertThat(html.indexOf("<section")).isNotEqualTo(html.lastIndexOf("<section"));
	}
}
