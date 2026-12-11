package com._42195km.msa.userrecapservice.application.dto.client;

import java.util.List;

/** 러닝 기록 한 페이지. last가 true면 마지막 페이지다. */
public record RunningRecordPage(
	List<GetRunningRecordAppResponseDto> content,
	boolean last
) {
}
