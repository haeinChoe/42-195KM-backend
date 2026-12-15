package com._42195km.msa.user.application.dto.request;

import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 내부 배치 호출에서 한 묶음(청크) 사용자의 이메일을 조회할 때 받는 id 목록 */
public record UserEmailBatchRequestDto(
	@NotNull(message = "userIds는 필수입니다.")
	@Size(max = 1000, message = "한 번에 최대 1000명까지 조회할 수 있습니다.")
	List<UUID> userIds
) {
}
