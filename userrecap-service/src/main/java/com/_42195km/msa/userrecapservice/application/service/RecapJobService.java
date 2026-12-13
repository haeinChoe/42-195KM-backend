package com._42195km.msa.userrecapservice.application.service;

import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;

/** 월간 리캡 작업(recapJob)을 API로 시작하고 진행 상황을 읽는다. */
public interface RecapJobService {

	/**
	 * 해당 월의 작업을 비동기로 시작하고, 시작한 직후의 상태를 돌려준다(끝나기를 기다리지 않는다).
	 * 같은 월의 작업이 이미 실행 중이면 409(RECAP_JOB_ALREADY_RUNNING), 그 달의 발송이 이미 시작됐으면
	 * 409(RECAP_ALREADY_DELIVERED), 월 형식이 틀리면 400 비즈니스 예외를 던진다.
	 */
	RecapJobExecutionInfo start(String targetMonth);

	/** 작업 실행 한 건의 현재 상태. recapJob의 실행이 아니거나 없으면 404 비즈니스 예외를 던진다. */
	RecapJobExecutionInfo get(long jobExecutionId);
}
