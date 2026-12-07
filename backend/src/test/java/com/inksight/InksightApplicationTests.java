package com.inksight;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// 실행 중인 서버가 파일 DB를 잠그므로 시험은 메모리 DB를 쓴다
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:test;MODE=MySQL")
class InksightApplicationTests {

	@Test
	void contextLoads() {
	}

}
