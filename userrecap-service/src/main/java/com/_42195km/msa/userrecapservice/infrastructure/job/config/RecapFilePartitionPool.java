package com._42195km.msa.userrecapservice.infrastructure.job.config;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 파티션 워커를 돌리는 스레드 풀. 풀 크기가 곧 동시에 도는 워커 수(상한)다.
 *
 * <p>풀(TaskExecutor)을 빈으로 직접 등록하지 않고 이 객체 안에 둔 이유는 BatchRecapJobService와 같다: Executor 타입 빈이
 * 하나라도 생기면 Spring Boot의 기본 applicationTaskExecutor가 만들어지지 않는다. 대신 이 객체가 닫힐 때 풀을 정리한다.</p>
 */
public class RecapFilePartitionPool implements DisposableBean {

	private final ThreadPoolTaskExecutor executor;

	public RecapFilePartitionPool(int size) {
		this.executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("recap-file-");
		// 한 작업은 워커를 파티션마다 하나씩(gridSize개) 제출하므로, 풀을 gridSize로 두면 모두 동시에 시작한다.
		// 서로 다른 달의 파일 작업이 겹치면(launcher가 2개까지 동시 실행을 허용한다) 두 번째 작업의 워커는 대기열에서 기다린다.
		// 풀이 상한이라 겹쳐도 S3와 DB 연결을 gridSize개 넘게 쓰지 않는다. 대기열이 0이면 이때 제출이 거절되므로 여유를 둔다
		executor.setCorePoolSize(size);
		executor.setMaxPoolSize(size);
		executor.setQueueCapacity(size * 4);
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds(30);
		executor.initialize();
	}

	public TaskExecutor executor() {
		return executor;
	}

	@Override
	public void destroy() {
		executor.shutdown();
	}
}
