package com._42195km.msa.userrecapservice;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(PostgresContainerConfig.class)
class UserrecapServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
