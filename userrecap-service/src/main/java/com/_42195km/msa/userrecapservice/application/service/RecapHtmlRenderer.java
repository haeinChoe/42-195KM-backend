package com._42195km.msa.userrecapservice.application.service;

import com._42195km.msa.userrecapservice.application.dto.RecapFileView;

/** 리캡 한 건을 사용자에게 보여 줄 HTML 문서 한 장으로 만든다 */
public interface RecapHtmlRenderer {

	/**
	 * 외부 파일, 스크립트 없이 이것만으로 열리는 HTML 문서(UTF-8)를 돌려준다.
	 * 값은 모두 이스케이프되어 들어가므로 view의 글자에 HTML이 들어 있어도 문서 구조를 깨지 못한다.
	 */
	String render(RecapFileView view);
}
