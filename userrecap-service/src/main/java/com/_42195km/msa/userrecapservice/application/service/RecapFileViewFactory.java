package com._42195km.msa.userrecapservice.application.service;

import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com._42195km.msa.userrecapservice.application.dto.RecapFileView;
import com._42195km.msa.userrecapservice.domain.model.Recap;
import com._42195km.msa.userrecapservice.domain.model.SummaryDetail;
import com._42195km.msa.userrecapservice.domain.model.strategy.SummaryType;

import lombok.extern.slf4j.Slf4j;

/**
 * 저장된 리캡(통계 항목별 한 행)을 파일에 찍을 문구로 바꾼다.
 *
 * <p>값의 단위는 코드에서 강제되지 않는다(openapi.yaml: "단위는 앱이 정하며 변환하지 않는다"). 이 파일은 프로젝트가 쓰는 단위를 가정한다:
 * 거리는 km, 페이스는 1km를 달리는 데 걸린 시간을 분 단위 소수로 쓴 값이다(예: 5.5 = 5분 30초/km. 프로젝트 README의 "누적 달린 거리(Km)",
 * 데모 데이터의 "분/km 소수"). 앱이 다른 단위를 쓰기 시작하면 이 클래스를 같이 고쳐야 한다.</p>
 *
 * <p>사용자 백분율(userPercentile)은 "나보다 좋은 기록을 가진 사람의 비율"이고 1등은 0이다(SummaryType.percentiles).
 * 값이 작을수록 좋으므로 "상위 N%"로 그대로 읽는다. 좋은 기록의 기준은 항목마다 달라서(거리는 클수록, 페이스는 작을수록)
 * 평균과의 비교 문구는 항목별로 따로 만든다.</p>
 */
@Slf4j
public final class RecapFileViewFactory {

	private static final Locale LOCALE = Locale.KOREA;
	/** 0이 1등이라 "상위 0.0%"처럼 보이는 것을 피하는 하한. 이보다 작으면 "상위 0.1% 이내"로 쓴다 */
	private static final double TOP_FLOOR = 0.1;

	private RecapFileViewFactory() {
	}

	/**
	 * 한 사용자의 한 달 리캡 행들로 파일 내용을 만든다. 알려진 통계 항목이 하나도 없으면(행이 없거나 모르는 이름뿐이면)
	 * 보여 줄 것이 없으므로 비어 있다.
	 */
	public static Optional<RecapFileView> create(String targetMonth, List<Recap> recaps) {
		List<RecapFileView.Item> items = recaps.stream()
			.map(Recap::getRecapDetail)
			.map(detail -> SummaryType.fromName(detail.getName())
				.map(type -> new Typed(type, detail))
				.orElseGet(() -> {
					// 항목 이름이 바뀐 뒤에 남은 예전 행. 어떤 단위로 보여 줄지 알 수 없어 뺀다
					log.warn("알 수 없는 리캡 항목 이름을 건너뜁니다: {}", detail.getName());
					return null;
				}))
			.filter(java.util.Objects::nonNull)
			.sorted(Comparator.comparing(typed -> typed.type().ordinal()))
			.map(RecapFileViewFactory::toItem)
			.toList();
		if (items.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(new RecapFileView(title(targetMonth), items));
	}

	static String title(String targetMonth) {
		YearMonth month = YearMonth.parse(targetMonth);
		return month.getYear() + "년 " + month.getMonthValue() + "월 러닝 리캡";
	}

	private static RecapFileView.Item toItem(Typed typed) {
		SummaryDetail d = typed.detail();
		double value = d.getStatistics();
		double average = d.getAverageStatistics();
		return switch (typed.type()) {
			case MONTHLY_CUMULATIVE_DISTANCE -> new RecapFileView.Item(
				typed.type().getName(), km(value), km(average), distanceComparison(value, average),
				percentileText(d.getUserPercentile()), bar(d.getUserPercentile()));
			case MONTHLY_AVERAGE_PACE -> new RecapFileView.Item(
				typed.type().getName(), pace(value), pace(average), paceComparison(value, average),
				percentileText(d.getUserPercentile()), bar(d.getUserPercentile()));
		};
	}

	static String km(double km) {
		return String.format(LOCALE, "%,.1f km", km);
	}

	/** 분 단위 소수를 "5분 46초/km"로. 반올림은 초 단위로 먼저 해서 "5분 60초"가 나오지 않게 한다 */
	static String pace(double minutesPerKm) {
		long seconds = Math.round(minutesPerKm * 60);
		return String.format(LOCALE, "%d분 %02d초/km", seconds / 60, seconds % 60);
	}

	static String distanceComparison(double value, double average) {
		// 화면에 보이는 소수 첫째 자리 기준으로 같으면 "같다"고 쓴다 (0.0 km 차이를 "더 달렸다"고 하지 않는다)
		long diffTenths = Math.round(value * 10) - Math.round(average * 10);
		if (diffTenths == 0) {
			return "평균과 같아요";
		}
		String diff = String.format(LOCALE, "%,.1f km", Math.abs(diffTenths) / 10.0);
		return diffTenths > 0 ? "평균보다 " + diff + " 더 달렸어요" : "평균보다 " + diff + " 덜 달렸어요";
	}

	/** 페이스는 작을수록 빠르다 */
	static String paceComparison(double value, double average) {
		long diffSeconds = Math.round(value * 60) - Math.round(average * 60);
		if (diffSeconds == 0) {
			return "평균과 같아요";
		}
		String diff = formatSeconds(Math.abs(diffSeconds));
		return diffSeconds < 0 ? "평균보다 1km당 " + diff + " 빨라요" : "평균보다 1km당 " + diff + " 느려요";
	}

	private static String formatSeconds(long seconds) {
		return seconds >= 60 ? (seconds / 60) + "분 " + (seconds % 60) + "초" : seconds + "초";
	}

	/** "상위 N%". 사용자 백분율은 나보다 좋은 사람의 비율이므로 그대로 상위 N%다 */
	static String percentileText(double percentile) {
		if (Double.isNaN(percentile)) {
			return "-";
		}
		double p = clamp(percentile);
		if (p < TOP_FLOOR) {
			return String.format(LOCALE, "상위 %.1f%% 이내", TOP_FLOOR);
		}
		return String.format(LOCALE, "상위 %.1f%%", p);
	}

	/** 순위가 높을수록(백분율이 작을수록) 막대가 길다 */
	static int bar(double percentile) {
		return Double.isNaN(percentile) ? 0 : (int)Math.round(100 - clamp(percentile));
	}

	private static double clamp(double percentile) {
		return Math.max(0, Math.min(100, percentile));
	}

	private record Typed(SummaryType type, SummaryDetail detail) {
	}
}
