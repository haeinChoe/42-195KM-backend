package com._42195km.msa.userrecapservice.application.service;

import java.util.Optional;

import com._42195km.msa.common.exception.CustomBusinessException;
import com._42195km.msa.userrecapservice.application.exception.UserRecapServiceCode;
import com._42195km.msa.userrecapservice.domain.model.RecapPublication;

/**
 * 그 달의 리캡 파일을 만들어도 되는 상태인지 판단한다. 작업을 시작할 때(요청에 바로 409로 답하려고)와
 * 작업의 첫 단계(시작을 기다리는 사이 상태가 바뀌었을 수 있어서)가 같은 규칙을 쓴다.
 */
public final class RecapFileJobGuard {

	private RecapFileJobGuard() {
	}

	/**
	 * 만들어도 되면 발행을 그대로 돌려준다.
	 * 허용: CALCULATED, FILES_READY(다시 돌리면 빠진 파일만 채운다).
	 * 거절: 발행이 없다(RECAP_NOT_CALCULATED), 발송이 시작됐다(RECAP_DELIVERY_ALREADY_STARTED). 둘 다 409다.
	 */
	public static RecapPublication requireBuildable(Optional<RecapPublication> publication) {
		RecapPublication found = publication
			.orElseThrow(() -> CustomBusinessException.from(UserRecapServiceCode.RECAP_NOT_CALCULATED));
		if (!found.getStatus().canBuildFiles()) {
			// canBuildFiles()가 아닌 상태는 발송이 시작된 상태뿐이다. 새 상태가 생기면 이 분기도 다시 본다
			throw CustomBusinessException.from(UserRecapServiceCode.RECAP_DELIVERY_ALREADY_STARTED);
		}
		return found;
	}
}
