package com._42195km.msa.userrecapservice.application.service;

import java.time.YearMonth;

import com._42195km.msa.userrecapservice.domain.repository.RecapMailSender.RecapMailMessage;

/** 메일에 담을 고정 열람 링크와 제목/본문(HTML·텍스트)을 만든다 */
public final class RecapMailContentFactory {

	private RecapMailContentFactory() {
	}

	public static RecapMailMessage create(String toEmail, String targetMonth, String publicBaseUrl, String rawToken) {
		YearMonth ym = YearMonth.parse(targetMonth);
		String base = stripTrailingSlash(publicBaseUrl);
		String linkUrl = base + "/api/v1/userRecaps/links/" + rawToken;
		String subject = "[42.195KM] " + ym.getYear() + "년 " + ym.getMonthValue() + "월 러닝 리캡이 도착했습니다";
		String htmlBody = """
			<!doctype html>
			<html lang="ko">
			<body style="font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; line-height: 1.6; color: #1f2937;">
			  <h2>%d년 %d월 러닝 리캡</h2>
			  <p>지난 한 달간의 러닝 기록 요약이 준비되었습니다.</p>
			  <p><a href="%s" style="display:inline-block;padding:12px 20px;background:#111827;color:#ffffff;text-decoration:none;border-radius:6px;">내 월간 리캡 열기</a></p>
			  <p style="font-size:13px;color:#6b7280;">위 링크는 발급일로부터 30일간 열람할 수 있습니다.<br/>버튼이 열리지 않으면 아래 주소를 복사해 열어주세요:<br/>%s</p>
			</body>
			</html>
			""".formatted(ym.getYear(), ym.getMonthValue(), linkUrl, linkUrl);
		String textBody = """
			%d년 %d월 42.195KM 러닝 리캡이 도착했습니다.
			아래 링크에서 확인하세요 (발급일로부터 30일간 유효):
			%s
			""".formatted(ym.getYear(), ym.getMonthValue(), linkUrl);
		return new RecapMailMessage(toEmail, subject, htmlBody, textBody);
	}

	private static String stripTrailingSlash(String url) {
		int end = url.length();
		while (end > 0 && url.charAt(end - 1) == '/') {
			end--;
		}
		return url.substring(0, end);
	}
}
