package com._42195km.msa.userrecapservice.presentation.dto.request;

/** targetMonth: 계산할 월(yyyy-MM). 형식 검사는 서비스에서 한다. */
public record StartRecapJobRequestDto(String targetMonth) {
}
