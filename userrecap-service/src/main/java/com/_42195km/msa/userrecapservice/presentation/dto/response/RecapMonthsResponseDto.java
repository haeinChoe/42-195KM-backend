package com._42195km.msa.userrecapservice.presentation.dto.response;

import java.util.List;

/** 리캡이 있는 월(yyyy-MM) 목록, 최신순 */
public record RecapMonthsResponseDto(List<String> months) {
}
