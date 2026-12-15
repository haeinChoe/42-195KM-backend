package com._42195km.msa.userrecapservice.application.service;

import com._42195km.msa.userrecapservice.application.dto.RecapJobExecutionInfo;

/** 월간 리캡 작업(계산 recapJob, 파일 recapFileJob)을 API로 시작하고 진행 상황을 읽는다. */
public interface RecapJobService {

	/**
	 * 해당 월의 작업을 비동기로 시작하고, 시작한 직후의 상태를 돌려준다(끝나기를 기다리지 않는다).
	 * 같은 월의 작업이 이미 실행 중이면 409(RECAP_JOB_ALREADY_RUNNING), 그 달의 발송이 이미 시작됐으면
	 * 409(RECAP_ALREADY_DELIVERED), 월 형식이 틀리면 400 비즈니스 예외를 던진다.
	 */
	RecapJobExecutionInfo start(String targetMonth);

	/**
	 * 해당 월의 리캡 파일 작업(recapFileJob)을 비동기로 시작하고, 시작한 직후의 상태를 돌려준다.
	 * 계산이 끝난(CALCULATED) 달, 또는 파일이 이미 만들어진(FILES_READY) 달에만 시작할 수 있다. 시작할 수 없으면 409 비즈니스 예외:
	 * 같은 월의 파일 작업이 이미 실행 중(RECAP_FILE_JOB_ALREADY_RUNNING), 같은 월의 계산 작업이 실행 중(RECAP_JOB_ALREADY_RUNNING),
	 * 계산된 적 없음(RECAP_NOT_CALCULATED), 발송이 이미 시작됨(RECAP_DELIVERY_ALREADY_STARTED). 월 형식이 틀리면 400이다.
	 */
	RecapJobExecutionInfo startFileJob(String targetMonth);

	/**
	 * 해당 월의 리캡 메일 발송 작업(recapDeliveryJob)을 비동기로 시작하고, 시작한 직후의 상태를 돌려준다.
	 * FILES_READY 또는 DELIVERING 상태의 달만 시작할 수 있으며, retryFailed=true이면 FAILED 행도 재시도 대상에 포함한다.
	 */
	RecapJobExecutionInfo startDeliveryJob(String targetMonth, boolean retryFailed);

	/** 작업 실행 한 건의 현재 상태. recapJob, recapFileJob, recapDeliveryJob의 실행이 아니거나 없으면 404 비즈니스 예외를 던진다. */
	RecapJobExecutionInfo get(long jobExecutionId);
}
