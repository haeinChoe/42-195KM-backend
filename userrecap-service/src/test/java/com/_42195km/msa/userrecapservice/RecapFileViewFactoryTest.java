package com._42195km.msa.userrecapservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com._42195km.msa.userrecapservice.application.dto.RecapFileView;
import com._42195km.msa.userrecapservice.application.service.RecapFileViewFactory;
import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.model.SummaryDetail;
import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;

/** 저장된 리캡 값이 파일의 문구(단위, 페이스 표기, "상위 N%", 평균 비교)로 올바르게 바뀌는지 확인한다. Spring 없이 돈다 */
class RecapFileViewFactoryTest {

	private static final UUID USER = UUID.randomUUID();

	@Test
	@DisplayName("제목은 월을 한글로 풀어 쓰고, 항목은 거리 -> 페이스 순서다 (입력 순서와 관계없다)")
	void titleAndOrder() {
		RecapFileView view = create(pace(5.5, 5.5, 50), distance(10, 10, 50));

		assertThat(view.title()).isEqualTo("2026년 11월 러닝 리캡");
		assertThat(view.items()).extracting(RecapFileView.Item::name).containsExactly("누적 거리", "평균 페이스");
	}

	@Test
	@DisplayName("거리는 km 단위 소수 첫째 자리, 평균과의 차이는 더 달렸는지 덜 달렸는지 문구로 쓴다")
	void distanceTexts() {
		RecapFileView.Item more = create(distance(42.5, 31.2, 12.34)).items().get(0);
		assertThat(more.value()).isEqualTo("42.5 km");
		assertThat(more.average()).isEqualTo("31.2 km");
		assertThat(more.comparison()).isEqualTo("평균보다 11.3 km 더 달렸어요");
		assertThat(more.percentile()).isEqualTo("상위 12.3%");
		assertThat(more.percentileBar()).isEqualTo(88);

		assertThat(create(distance(10, 12.5, 60)).items().get(0).comparison()).isEqualTo("평균보다 2.5 km 덜 달렸어요");
		// 화면에 보이는 값이 같으면 같다고 쓴다
		assertThat(create(distance(10.04, 10.01, 60)).items().get(0).comparison()).isEqualTo("평균과 같아요");
		// 천 단위 구분
		assertThat(create(distance(1234.56, 100, 0)).items().get(0).value()).isEqualTo("1,234.6 km");
	}

	@Test
	@DisplayName("페이스는 분 단위 소수를 'M분 SS초/km'로 쓰고(5.5 = 5분 30초), 초 반올림이 60초가 되면 분을 올린다")
	void paceTexts() {
		RecapFileView.Item item = create(pace(5.5, 5.75, 40)).items().get(0);
		assertThat(item.value()).isEqualTo("5분 30초/km");
		assertThat(item.average()).isEqualTo("5분 45초/km");
		// 평균보다 15초 빠르다 (페이스는 작을수록 빠르다)
		assertThat(item.comparison()).isEqualTo("평균보다 1km당 15초 빨라요");

		assertThat(create(pace(5.999, 5.0, 40)).items().get(0).value()).isEqualTo("6분 00초/km");
		assertThat(create(pace(4.0, 4.0, 40)).items().get(0).value()).isEqualTo("4분 00초/km");
		assertThat(create(pace(6.0, 5.0, 40)).items().get(0).comparison()).isEqualTo("평균보다 1km당 1분 0초 느려요");
		assertThat(create(pace(5.0, 5.0, 40)).items().get(0).comparison()).isEqualTo("평균과 같아요");
	}

	@Test
	@DisplayName("userPercentile은 '나보다 좋은 기록을 가진 사람의 비율'이라 그대로 '상위 N%'다 (1등은 0이라 '상위 0.1% 이내')")
	void percentileMeansShareOfBetterRunners() {
		assertThat(create(distance(10, 10, 0)).items().get(0).percentile()).isEqualTo("상위 0.1% 이내");
		assertThat(create(distance(10, 10, 0.05)).items().get(0).percentile()).isEqualTo("상위 0.1% 이내");
		assertThat(create(distance(10, 10, 0)).items().get(0).percentileBar()).isEqualTo(100);
		assertThat(create(distance(10, 10, 0.1)).items().get(0).percentile()).isEqualTo("상위 0.1%");
		assertThat(create(distance(10, 10, 50)).items().get(0).percentile()).isEqualTo("상위 50.0%");
		assertThat(create(distance(10, 10, 99.96)).items().get(0).percentile()).isEqualTo("상위 100.0%");
		assertThat(create(distance(10, 10, 99.96)).items().get(0).percentileBar()).isZero();
		// 범위 밖 값은 0~100으로 맞춘다 (막대가 넘치지 않는다)
		assertThat(create(distance(10, 10, 130)).items().get(0).percentileBar()).isZero();
		assertThat(create(distance(10, 10, -5)).items().get(0).percentileBar()).isEqualTo(100);
	}

	@Test
	@DisplayName("보여 줄 항목이 없으면(행이 없다) 비어 있다")
	void emptyWhenNothingToShow() {
		assertThat(RecapFileViewFactory.create("2026-11", List.of())).isEmpty();
	}

	@Test
	@DisplayName("사용자를 알아볼 수 있는 값(id)은 파일 내용에 들어가지 않는다")
	void viewHasNoUserIdentifier() {
		assertThat(create(distance(10, 10, 50), pace(5, 5, 50)).toString()).doesNotContain(USER.toString());
	}

	private static RecapFileView create(Recap... recaps) {
		return RecapFileViewFactory.create("2026-11", List.of(recaps)).orElseThrow();
	}

	private static Recap distance(double value, double average, double percentile) {
		return Recap.of(USER, "2026-11",
			SummaryDetail.of(SummaryType.MONTHLY_CUMULATIVE_DISTANCE, value, average, percentile));
	}

	private static Recap pace(double value, double average, double percentile) {
		return Recap.of(USER, "2026-11", SummaryDetail.of(SummaryType.MONTHLY_AVERAGE_PACE, value, average, percentile));
	}
}
