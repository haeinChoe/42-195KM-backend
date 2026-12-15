package com._42195km.msa.userrecapservice;

import java.util.Arrays;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.StringUtils;

@SpringBootApplication(scanBasePackages = {"com._42195km.msa.userrecapservice", "com._42195km.msa.common"})
@EnableFeignClients
@EnableScheduling
public class UserrecapServiceApplication {

	public static void main(String[] args) {
		if (isBatchMode(args)) {
			SpringApplication app = new SpringApplication(UserrecapServiceApplication.class);
			app.setWebApplicationType(WebApplicationType.NONE);
			ConfigurableApplicationContext ctx = app.run(args);
			System.exit(SpringApplication.exit(ctx));
			return;
		}
		SpringApplication.run(UserrecapServiceApplication.class, args);
	}

	private static boolean isBatchMode(String[] args) {
		if (StringUtils.hasText(System.getenv("RECAP_BATCH_JOB"))) {
			return true;
		}
		return Arrays.stream(args)
			.anyMatch(arg -> arg.startsWith("--recap.batch.job=") && arg.length() > "--recap.batch.job=".length());
	}
}
