package com._42195km.msa.userrecapservice.infrastructure.job.config;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 발송 파티션 워커를 돌리는 스레드 풀 (Executor 타입 빈으로 직접 노출하지 않기 위해 래퍼로 감싼다) */
public class RecapDeliveryPartitionPool implements DisposableBean {

	private final ThreadPoolTaskExecutor executor;

	public RecapDeliveryPartitionPool(int size) {
		this.executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("recap-delivery-");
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
