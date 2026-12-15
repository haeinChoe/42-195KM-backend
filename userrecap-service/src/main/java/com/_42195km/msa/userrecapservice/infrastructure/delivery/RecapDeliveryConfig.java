package com._42195km.msa.userrecapservice.infrastructure.delivery;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.services.sesv2.SesV2Client;

@Configuration
@EnableConfigurationProperties(RecapDeliveryProperties.class)
public class RecapDeliveryConfig {

	@Bean(destroyMethod = "close")
	public SesV2Client recapSesClient(RecapDeliveryProperties properties) {
		return SesClientFactory.create(properties.ses());
	}

	@Bean
	public RecapDeliveryRateLimiter recapDeliveryRateLimiter(RecapDeliveryProperties properties) {
		return new RecapDeliveryRateLimiter(properties.rateLimitPerSecond());
	}
}
