package com._42195km.msa.userrecapservice.infrastructure.file;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.springframework.stereotype.Component;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import com._42195km.msa.userrecapservice.application.dto.RecapFileView;
import com._42195km.msa.userrecapservice.application.service.RecapHtmlRenderer;

/**
 * Thymeleaf로 리캡 HTML을 만든다.
 *
 * <p>spring-boot-starter-thymeleaf가 아니라 코어(org.thymeleaf:thymeleaf)만 쓰는 이유: 이 서비스는 REST API이고 HTML은 화면으로 내보내지
 * 않고 S3 파일로만 만든다. 스타터를 넣으면 ThymeleafAutoConfiguration이 MVC 뷰 리졸버(ThymeleafViewResolver)와 템플릿 위치 점검,
 * spring.thymeleaf.* 설정을 함께 켜서 쓰지 않는 웹 계층이 바뀐다. 코어의 TemplateEngine은 독립 실행이 공식 지원되는 사용법이다
 * (Thymeleaf 문서 "Using Thymeleaf" 3.x의 standalone TemplateEngine + ClassLoaderTemplateResolver).
 * 스프링 연동(thymeleaf-spring6, SpEL)이 필요하지 않으므로 기본 표준 방언(OGNL)을 쓴다.</p>
 *
 * <p>TemplateEngine은 설정이 끝나면 스레드 안전하므로 파티션 워커들이 하나를 같이 쓴다.
 * {@code th:text}는 값을 HTML 이스케이프해서 출력한다(th:utext를 쓰지 않는다).</p>
 */
@Component
public class ThymeleafRecapHtmlRenderer implements RecapHtmlRenderer {

	private static final String TEMPLATE = "recap/monthly-recap";

	private final TemplateEngine engine;

	public ThymeleafRecapHtmlRenderer() {
		ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
		resolver.setPrefix("templates/");
		resolver.setSuffix(".html");
		resolver.setTemplateMode(TemplateMode.HTML);
		resolver.setCharacterEncoding(StandardCharsets.UTF_8.name());
		// 템플릿은 jar 안에 있어 실행 중에 바뀌지 않는다. 한 번 읽어 두고 계속 쓴다 (기본값이기도 하다)
		resolver.setCacheable(true);

		this.engine = new TemplateEngine();
		engine.setTemplateResolver(resolver);
	}

	@Override
	public String render(RecapFileView view) {
		Context context = new Context(Locale.KOREA);
		context.setVariable("view", view);
		return engine.process(TEMPLATE, context);
	}
}
