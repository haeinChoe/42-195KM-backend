package com._42195km.msa.common.exception;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.servlet.error.DefaultErrorAttributes;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;

import com._42195km.msa.common.code.CommonServiceCode;
import com._42195km.msa.common.code.ServiceCode;

import jakarta.servlet.RequestDispatcher;

/**
 * Spring Boot의 /error(BasicErrorController)가 내보내는 본문을 envelope으로 바꾼다.
 *
 * <p>GlobalExceptionHandler는 컨트롤러 단계의 예외만 받는다. 서블릿 필터(예: auth-service의 Spring Security)가
 * sendError로 내는 오류나 컨테이너가 컨트롤러 앞에서 내는 오류는 /error로 가므로, 기본 오류 속성
 * ({timestamp, status, error, path})이 그대로 나간다. 그것을 {code, message, status}로 맞춘다.
 * Boot의 DefaultErrorAttributes는 이 빈이 있으면 등록되지 않는다(@ConditionalOnMissingBean).</p>
 *
 * <p>예외 메시지와 스택은 어떤 경우에도 담지 않는다.</p>
 */
@Component
public class GlobalErrorAttributes extends DefaultErrorAttributes {

	@Override
	public Map<String, Object> getErrorAttributes(WebRequest webRequest, ErrorAttributeOptions options) {
		Object attribute = webRequest.getAttribute(RequestDispatcher.ERROR_STATUS_CODE, RequestAttributes.SCOPE_REQUEST);
		int status = attribute instanceof Integer value ? value : 500;
		ServiceCode code = CommonServiceCode.fromHttpStatus(status);
		Map<String, Object> attributes = new LinkedHashMap<>();
		attributes.put("code", code.getCode());
		attributes.put("message", code.getMessage());
		attributes.put("status", status);
		return attributes;
	}
}
